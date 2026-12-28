import assert from "node:assert/strict";
import { describe, it } from "node:test";
import type { SSECallbacks } from "../services/api";
import type { ConversationDto } from "../types/dto";
import {
  applyNodeUpdate,
  applyPartDelta,
  startConversationStream,
  type ConversationStreamEvent,
} from "./conversation-stream";

function createConversation(): ConversationDto {
  return {
    id: "conv-1",
    assistantId: "assistant-1",
    title: "Test Conversation",
    messages: [
      {
        id: "node-0",
        selectIndex: 0,
        messages: [
          {
            id: "msg-0",
            role: "USER",
            parts: [{ type: "text", text: "Hi" }],
            createdAt: "2026-01-01T12:00:00",
          },
        ],
      },
      {
        id: "node-1",
        selectIndex: 0,
        messages: [
          {
            id: "msg-1",
            role: "ASSISTANT",
            parts: [
              {
                type: "reasoning",
                reasoning: "Step 1",
                createdAt: "2026-01-01T12:00:01Z",
                finishedAt: null,
              },
              { type: "text", text: "Hello" },
            ],
            createdAt: "2026-01-01T12:00:01",
          },
        ],
      },
    ],
    chatSuggestions: [],
    isPinned: false,
    createAt: 1000,
    updateAt: 1000,
    isGenerating: true,
  };
}

describe("applyPartDelta", () => {
  it("matches full node_update state for text and reasoning deltas", () => {
    const base = createConversation();

    const afterReasoning = applyPartDelta(base, {
      type: "part_delta",
      seq: 2,
      conversationId: "conv-1",
      nodeId: "node-1",
      nodeIndex: 1,
      messageId: "msg-1",
      partIndex: 0,
      partType: "reasoning",
      delta: " -> Step 2",
      updateAt: 1100,
      isGenerating: true,
      serverTime: 1100,
    });
    assert.ok(afterReasoning);

    const afterText = applyPartDelta(afterReasoning, {
      type: "part_delta",
      seq: 3,
      conversationId: "conv-1",
      nodeId: "node-1",
      nodeIndex: 1,
      messageId: "msg-1",
      partIndex: 1,
      partType: "text",
      delta: " world!",
      updateAt: 1200,
      isGenerating: false,
      serverTime: 1200,
    });
    assert.ok(afterText);

    const viaNodeUpdate = applyNodeUpdate(base, {
      type: "node_update",
      seq: 3,
      conversationId: "conv-1",
      nodeId: "node-1",
      nodeIndex: 1,
      node: {
        id: "node-1",
        selectIndex: 0,
        messages: [
          {
            id: "msg-1",
            role: "ASSISTANT",
            parts: [
              {
                type: "reasoning",
                reasoning: "Step 1 -> Step 2",
                createdAt: "2026-01-01T12:00:01Z",
                finishedAt: null,
              },
              { type: "text", text: "Hello world!" },
            ],
            createdAt: "2026-01-01T12:00:01",
          },
        ],
      },
      updateAt: 1200,
      isGenerating: false,
      serverTime: 1200,
    });

    assert.deepEqual(afterText, viaNodeUpdate);
    // Unchanged node keeps reference identity
    assert.equal(afterText.messages[0], base.messages[0]);
  });

  it("returns null when target node, message, or part is missing or mismatched", () => {
    const base = createConversation();

    assert.equal(
      applyPartDelta(base, {
        type: "part_delta",
        seq: 2,
        conversationId: "conv-1",
        nodeId: "missing-node",
        nodeIndex: 9,
        messageId: "msg-1",
        partIndex: 1,
        partType: "text",
        delta: "!",
        updateAt: 1100,
        isGenerating: true,
        serverTime: 1100,
      }),
      null,
    );

    assert.equal(
      applyPartDelta(base, {
        type: "part_delta",
        seq: 2,
        conversationId: "conv-1",
        nodeId: "node-1",
        nodeIndex: 1,
        messageId: "msg-1",
        partIndex: 0,
        partType: "text", // part 0 is reasoning, not text
        delta: "!",
        updateAt: 1100,
        isGenerating: true,
        serverTime: 1100,
      }),
      null,
    );
  });
});

describe("startConversationStream", () => {
  it("opens conversation with a single SSE request and no redundant REST fetch", () => {
    const controller = new AbortController();
    const initial = createConversation();
    let streamCalls = 0;
    let fetchCalls = 0;
    let latestDetail: ConversationDto | null = null;
    let latestLoading = false;
    let latestError: string | null = "stale";
    let callbacks: SSECallbacks<ConversationStreamEvent> | undefined;

    const stop = startConversationStream({
      conversationId: "conv-1",
      signal: controller.signal,
      openStream: async (_url, cb) => {
        streamCalls += 1;
        callbacks = cb;
      },
      fetchSnapshot: async () => {
        fetchCalls += 1;
        return initial;
      },
      onDetail: (detail) => {
        latestDetail = detail;
      },
      onSummaryUpdate: () => {},
      onError: (err) => {
        latestError = err;
      },
      onLoadingChange: (loading) => {
        latestLoading = loading;
      },
      onToastError: () => {},
      onServerTime: () => {},
      fallbackErrorMessage: "Failed to load",
    });

    assert.equal(streamCalls, 1);
    assert.equal(fetchCalls, 0);
    assert.equal(latestLoading, true);
    assert.equal(latestError, null);

    callbacks?.onMessage({
      event: "snapshot",
      data: {
        type: "snapshot",
        seq: 1,
        conversation: initial,
        serverTime: 1000,
      },
    });

    assert.deepEqual(latestDetail, initial);
    assert.equal(latestLoading, false);
    assert.equal(fetchCalls, 0);

    stop();
  });

  it("recovers via REST snapshot when a sequence gap or missing part is detected", async () => {
    const controller = new AbortController();
    const initial = createConversation();
    const recovered: ConversationDto = {
      ...initial,
      updateAt: 2000,
      isGenerating: false,
      messages: [
        initial.messages[0],
        {
          ...initial.messages[1],
          messages: [
            {
              ...initial.messages[1].messages[0],
              parts: [
                initial.messages[1].messages[0].parts[0],
                { type: "text", text: "Hello recovered world" },
              ],
            },
          ],
        },
      ],
    };

    let fetchCalls = 0;
    let latestDetail: ConversationDto | null = null;
    let callbacks: SSECallbacks<ConversationStreamEvent> | undefined;

    const stop = startConversationStream({
      conversationId: "conv-1",
      signal: controller.signal,
      openStream: async (_url, cb) => {
        callbacks = cb;
      },
      fetchSnapshot: async () => {
        fetchCalls += 1;
        return recovered;
      },
      onDetail: (detail) => {
        latestDetail = detail;
      },
      onSummaryUpdate: () => {},
      onError: () => {},
      onLoadingChange: () => {},
      onToastError: () => {},
      onServerTime: () => {},
      fallbackErrorMessage: "Failed to load",
    });

    callbacks?.onMessage({
      event: "snapshot",
      data: { type: "snapshot", seq: 1, conversation: initial, serverTime: 1000 },
    });

    // Normal seq=2 delta applies in-place without REST fetch
    callbacks?.onMessage({
      event: "part_delta",
      data: {
        type: "part_delta",
        seq: 2,
        conversationId: "conv-1",
        nodeId: "node-1",
        nodeIndex: 1,
        messageId: "msg-1",
        partIndex: 1,
        partType: "text",
        delta: "!",
        updateAt: 1100,
        isGenerating: true,
        serverTime: 1100,
      },
    });
    assert.equal(fetchCalls, 0);

    // Sequence gap (seq=5 after seq=2) triggers REST snapshot recovery
    callbacks?.onMessage({
      event: "part_delta",
      data: {
        type: "part_delta",
        seq: 5,
        conversationId: "conv-1",
        nodeId: "node-1",
        nodeIndex: 1,
        messageId: "msg-1",
        partIndex: 1,
        partType: "text",
        delta: " skipped",
        updateAt: 1500,
        isGenerating: true,
        serverTime: 1500,
      },
    });

    await Promise.resolve();
    await Promise.resolve();
    assert.equal(fetchCalls, 1);
    assert.deepEqual(latestDetail, recovered);

    stop();
  });

  it("surfaces stream startup errors into detailError and stops loading", () => {
    const controller = new AbortController();
    let latestDetail: ConversationDto | null = createConversation();
    let latestLoading = true;
    let latestError: string | null = null;
    let callbacks: SSECallbacks<ConversationStreamEvent> | undefined;

    const stop = startConversationStream({
      conversationId: "conv-1",
      signal: controller.signal,
      openStream: async (_url, cb) => {
        callbacks = cb;
      },
      fetchSnapshot: async () => createConversation(),
      onDetail: (detail) => {
        latestDetail = detail;
      },
      onSummaryUpdate: () => {},
      onError: (err) => {
        latestError = err;
      },
      onLoadingChange: (loading) => {
        latestLoading = loading;
      },
      onToastError: () => {},
      onServerTime: () => {},
      fallbackErrorMessage: "Failed to load",
    });

    callbacks?.onError?.(new Error("Connection refused"));

    assert.equal(latestError, "Connection refused");
    assert.equal(latestDetail, null);
    assert.equal(latestLoading, false);

    stop();
  });
});
