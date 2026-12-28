import type { SSECallbacks } from "../services/api";
import type {
  ConversationDto,
  ConversationErrorEventDto,
  ConversationNodeUpdateEventDto,
  ConversationPartDeltaEventDto,
  ConversationSnapshotEventDto,
} from "../types/dto";

export type ConversationStreamEvent =
  | ConversationSnapshotEventDto
  | ConversationNodeUpdateEventDto
  | ConversationPartDeltaEventDto
  | ConversationErrorEventDto;

export function applyNodeUpdate(
  conversation: ConversationDto,
  event: ConversationNodeUpdateEventDto,
): ConversationDto {
  if (conversation.id !== event.conversationId) {
    return conversation;
  }

  const nextNodes = [...conversation.messages];
  const indexById = nextNodes.findIndex((node) => node.id === event.nodeId);
  const targetIndex = indexById >= 0 ? indexById : event.nodeIndex;

  if (targetIndex < 0) {
    return conversation;
  }

  if (targetIndex < nextNodes.length) {
    nextNodes[targetIndex] = event.node;
  } else if (targetIndex === nextNodes.length) {
    nextNodes.push(event.node);
  } else {
    return conversation;
  }

  return {
    ...conversation,
    messages: nextNodes,
    updateAt: event.updateAt,
    isGenerating: event.isGenerating,
  };
}

export function applyPartDelta(
  conversation: ConversationDto,
  event: ConversationPartDeltaEventDto,
): ConversationDto | null {
  if (conversation.id !== event.conversationId) {
    return conversation;
  }

  const indexById = conversation.messages.findIndex((node) => node.id === event.nodeId);
  const targetNodeIndex =
    indexById >= 0
      ? indexById
      : event.nodeIndex >= 0 &&
          event.nodeIndex < conversation.messages.length &&
          conversation.messages[event.nodeIndex]?.id === event.nodeId
        ? event.nodeIndex
        : -1;

  if (targetNodeIndex < 0) {
    return null;
  }

  const targetNode = conversation.messages[targetNodeIndex];
  const messageIndex = targetNode.messages.findIndex((message) => message.id === event.messageId);
  if (messageIndex < 0) {
    return null;
  }

  const targetMessage = targetNode.messages[messageIndex];
  const targetPart = targetMessage.parts[event.partIndex];
  if (!targetPart) {
    return null;
  }

  let nextPart;
  if (event.partType === "text") {
    if (targetPart.type !== "text") {
      return null;
    }
    nextPart = {
      ...targetPart,
      text: targetPart.text + event.delta,
    };
  } else if (event.partType === "reasoning") {
    if (targetPart.type !== "reasoning") {
      return null;
    }
    nextPart = {
      ...targetPart,
      reasoning: targetPart.reasoning + event.delta,
    };
  } else {
    return null;
  }

  const nextParts = [...targetMessage.parts];
  nextParts[event.partIndex] = nextPart;

  const nextMessages = [...targetNode.messages];
  nextMessages[messageIndex] = {
    ...targetMessage,
    parts: nextParts,
  };

  const nextNodes = [...conversation.messages];
  nextNodes[targetNodeIndex] = {
    ...targetNode,
    messages: nextMessages,
  };

  return {
    ...conversation,
    messages: nextNodes,
    updateAt: event.updateAt,
    isGenerating: event.isGenerating,
  };
}

export interface ConversationStreamControllerOptions {
  conversationId: string;
  signal: AbortSignal;
  openStream: (
    url: string,
    callbacks: SSECallbacks<ConversationStreamEvent>,
    options: { signal: AbortSignal },
  ) => Promise<void>;
  fetchSnapshot: (url: string, options?: { signal?: AbortSignal }) => Promise<ConversationDto>;
  onDetail: (detail: ConversationDto | null) => void;
  onSummaryUpdate: (conversation: ConversationDto) => void;
  onError: (message: string | null) => void;
  onLoadingChange: (loading: boolean) => void;
  onToastError: (message: string) => void;
  onServerTime: (serverTime: number) => void;
  fallbackErrorMessage: string;
  onStreamErrorLog?: (error: Error) => void;
}

export function startConversationStream(options: ConversationStreamControllerOptions): () => void {
  const {
    conversationId,
    signal,
    openStream,
    fetchSnapshot,
    onDetail,
    onSummaryUpdate,
    onError,
    onLoadingChange,
    onToastError,
    onServerTime,
    fallbackErrorMessage,
    onStreamErrorLog,
  } = options;

  let active = true;
  let receivedSnapshot = false;
  let hasStreamError = false;
  let currentDetail: ConversationDto | null = null;
  let lastAppliedSeq: number | null = null;
  let resyncInFlight = false;
  let resyncNeededAfterCurrent = false;
  let syncGeneration = 0;

  onLoadingChange(true);
  onError(null);

  const triggerSnapshotResync = () => {
    if (!active) return;
    if (resyncInFlight) {
      resyncNeededAfterCurrent = true;
      return;
    }
    resyncInFlight = true;
    resyncNeededAfterCurrent = false;
    const generation = syncGeneration;

    void fetchSnapshot(`conversations/${conversationId}`, { signal })
      .then((snapshot) => {
        if (!active || generation !== syncGeneration) return;
        receivedSnapshot = true;
        currentDetail = snapshot;
        onDetail(snapshot);
        onSummaryUpdate(snapshot);
        onError(null);
        onLoadingChange(false);
      })
      .catch((err: unknown) => {
        if (!active || signal.aborted || generation !== syncGeneration) return;
        if (!receivedSnapshot) {
          const message = err instanceof Error && err.message ? err.message : fallbackErrorMessage;
          onError(message);
          onDetail(null);
          onLoadingChange(false);
        }
      })
      .finally(() => {
        if (generation !== syncGeneration) return;
        resyncInFlight = false;
        if (active && !signal.aborted && resyncNeededAfterCurrent) {
          resyncNeededAfterCurrent = false;
          triggerSnapshotResync();
        }
      });
  };

  void openStream(
    `conversations/${conversationId}/stream`,
    {
      onMessage: ({ event, data }) => {
        if (!active) return;

        if (event === "error" && data.type === "error") {
          onToastError(data.message);
          return;
        }

        if (event === "snapshot" && data.type === "snapshot") {
          syncGeneration += 1;
          resyncInFlight = false;
          resyncNeededAfterCurrent = false;
          receivedSnapshot = true;
          lastAppliedSeq = data.seq;
          currentDetail = data.conversation;
          onServerTime(data.serverTime);
          onDetail(data.conversation);
          onSummaryUpdate(data.conversation);
          onError(null);
          onLoadingChange(false);
          return;
        }

        if (event === "part_delta" && data.type === "part_delta") {
          onServerTime(data.serverTime);
          if (lastAppliedSeq !== null && data.seq <= lastAppliedSeq) {
            return;
          }
          if (resyncInFlight) {
            lastAppliedSeq = data.seq;
            resyncNeededAfterCurrent = true;
            return;
          }
          if (lastAppliedSeq !== null && data.seq > lastAppliedSeq + 1) {
            lastAppliedSeq = data.seq;
            triggerSnapshotResync();
            return;
          }
          if (!currentDetail) {
            lastAppliedSeq = data.seq;
            triggerSnapshotResync();
            return;
          }

          const next = applyPartDelta(currentDetail, data);
          if (next === null) {
            lastAppliedSeq = data.seq;
            triggerSnapshotResync();
            return;
          }

          lastAppliedSeq = data.seq;
          if (next !== currentDetail) {
            const prevGenerating = currentDetail.isGenerating;
            currentDetail = next;
            onDetail(next);
            if (prevGenerating !== next.isGenerating) {
              onSummaryUpdate(next);
            }
          }
          onError(null);
          onLoadingChange(false);
          return;
        }

        if (event === "node_update" && data.type === "node_update") {
          onServerTime(data.serverTime);
          if (lastAppliedSeq !== null && data.seq <= lastAppliedSeq) {
            return;
          }
          if (resyncInFlight) {
            lastAppliedSeq = data.seq;
            resyncNeededAfterCurrent = true;
            return;
          }
          if (lastAppliedSeq !== null && data.seq > lastAppliedSeq + 1) {
            lastAppliedSeq = data.seq;
            triggerSnapshotResync();
            return;
          }
          if (!currentDetail) {
            lastAppliedSeq = data.seq;
            triggerSnapshotResync();
            return;
          }

          const next = applyNodeUpdate(currentDetail, data);
          if (next === currentDetail) {
            if (currentDetail.id === data.conversationId) {
              lastAppliedSeq = data.seq;
              triggerSnapshotResync();
            }
            return;
          }

          lastAppliedSeq = data.seq;
          const prevGenerating = currentDetail.isGenerating;
          currentDetail = next;
          onDetail(next);
          if (prevGenerating !== next.isGenerating) {
            onSummaryUpdate(next);
          }
          onError(null);
          onLoadingChange(false);
        }
      },
      onError: (streamError) => {
        if (!active) return;
        hasStreamError = true;
        onStreamErrorLog?.(streamError);
        if (!receivedSnapshot) {
          onError(streamError.message || fallbackErrorMessage);
          onDetail(null);
          onLoadingChange(false);
        }
      },
      onClose: () => {
        if (!active || signal.aborted) return;
        if (!receivedSnapshot && !hasStreamError) {
          onError(fallbackErrorMessage);
          onDetail(null);
          onLoadingChange(false);
        }
      },
    },
    { signal },
  );

  return () => {
    active = false;
    syncGeneration += 1;
    resyncInFlight = false;
    resyncNeededAfterCurrent = false;
  };
}
