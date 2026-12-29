import * as React from "react";
import { act, cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";

import "~/i18n";
import i18n from "~/i18n";
import { LiveAnnouncerProvider } from "~/components/live-announcer";
import { ConversationSearchButton } from "~/components/conversation-search-button";
import { ConversationSidebar } from "~/components/conversation-sidebar";
import { InfiniteScrollArea } from "~/components/extended/infinite-scroll-area";
import { CodeBlock, CodeBlockCopyButton } from "~/components/markdown/code-block";
import { AudioPart } from "~/components/message/parts/audio-part";
import { ImagePart } from "~/components/message/parts/image-part";
import { VideoPart } from "~/components/message/parts/video-part";
import { SidebarProvider } from "~/components/ui/sidebar";
import { ThemeProvider } from "~/components/theme-provider";
import { WebAuthGate } from "~/components/web-auth-gate";
import { WorkbenchHost } from "~/components/workbench/workbench-host";
import { HydrateFallback } from "~/root";

const apiMock = vi.hoisted(() => ({
  get: vi.fn(),
  onWebAuthRequired: vi.fn(),
  requestWebAuthToken: vi.fn(),
  webAuthListeners: new Set<() => void>(),
}));

const clipboardMock = vi.hoisted(() => ({
  copyTextToClipboard: vi.fn(),
}));

vi.mock("~/services/api", () => ({
  default: {
    get: apiMock.get,
  },
  onWebAuthRequired: (listener: () => void) => {
    apiMock.webAuthListeners.add(listener);
    apiMock.onWebAuthRequired(listener);
    return () => {
      apiMock.webAuthListeners.delete(listener);
    };
  },
  requestWebAuthToken: apiMock.requestWebAuthToken,
  clearWebAuthToken: vi.fn(),
  notifyWebAuthRequired: vi.fn(),
}));

vi.mock("~/lib/clipboard", () => ({
  copyTextToClipboard: clipboardMock.copyTextToClipboard,
}));

function setupDomGlobals() {
  if (!window.matchMedia) {
    Object.defineProperty(window, "matchMedia", {
      writable: true,
      value: vi.fn().mockImplementation((query: string) => ({
        matches: false,
        media: query,
        onchange: null,
        addListener: vi.fn(),
        removeListener: vi.fn(),
        addEventListener: vi.fn(),
        removeEventListener: vi.fn(),
        dispatchEvent: vi.fn(),
      })),
    });
  }

  if (!globalThis.ResizeObserver) {
    globalThis.ResizeObserver = class ResizeObserver {
      observe() {}
      unobserve() {}
      disconnect() {}
    };
  }
}

beforeEach(async () => {
  setupDomGlobals();
  await i18n.changeLanguage("en-US");
  apiMock.get.mockReset();
  apiMock.requestWebAuthToken.mockReset();
  apiMock.webAuthListeners.clear();
  clipboardMock.copyTextToClipboard.mockReset();
});

afterEach(() => {
  cleanup();
  vi.useRealTimers();
  vi.restoreAllMocks();
});

describe("WebAuthGate", () => {
  it("associates error text via aria-invalid and aria-describedby and announces with role=alert without moving focus", async () => {
    const rafCallbacks: FrameRequestCallback[] = [];
    vi.spyOn(window, "requestAnimationFrame").mockImplementation((cb) => {
      rafCallbacks.push(cb);
      return rafCallbacks.length;
    });

    render(<WebAuthGate />);

    act(() => {
      for (const listener of apiMock.webAuthListeners) {
        listener();
      }
    });

    const input = screen.getByPlaceholderText("Access password");
    expect(input.getAttribute("aria-invalid")).toBe("false");
    expect(input.getAttribute("aria-describedby")).toBeNull();

    const submitButton = screen.getByRole("button", { name: "Unlock" });
    submitButton.focus();
    fireEvent.click(submitButton);

    const alert = screen.getByRole("alert");
    expect(alert.textContent).toBe("Please enter your access password.");
    expect(alert.id).toBeTruthy();
    expect(input.getAttribute("aria-invalid")).toBe("true");
    expect(input.getAttribute("aria-describedby")).toBe(alert.id);
    expect(document.activeElement).toBe(submitButton);

    // Repeating the same empty submit clears and restores on next animation frame.
    fireEvent.click(submitButton);
    expect(screen.queryByRole("alert")).toBeNull();
    act(() => {
      rafCallbacks[0]?.(16);
    });
    expect(screen.getByRole("alert").textContent).toBe("Please enter your access password.");

    // Submitting an invalid password displays the API error in role=alert.
    apiMock.requestWebAuthToken.mockRejectedValueOnce(new Error("Invalid password"));
    fireEvent.change(input, { target: { value: "wrong-pass" } });
    await act(async () => {
      fireEvent.click(submitButton);
    });

    const apiAlert = screen.getByRole("alert");
    expect(apiAlert.textContent).toBe("Invalid password");
    expect(input.getAttribute("aria-invalid")).toBe("true");
    expect(input.getAttribute("aria-describedby")).toBe(apiAlert.id);
  });
});

describe("CodeBlockCopyButton", () => {
  it("announces Copied politely via LiveAnnouncer and updates aria-label on repeated clicks", async () => {
    const rafCallbacks: FrameRequestCallback[] = [];
    vi.spyOn(window, "requestAnimationFrame").mockImplementation((cb) => {
      rafCallbacks.push(cb);
      return rafCallbacks.length;
    });
    clipboardMock.copyTextToClipboard.mockResolvedValue(undefined);

    render(
      <LiveAnnouncerProvider>
        <CodeBlock code="const x = 1;" language="ts">
          <CodeBlockCopyButton />
        </CodeBlock>
      </LiveAnnouncerProvider>,
    );

    const button = screen.getByRole("button", { name: "Copy code" });
    const politeRegion = screen.getByRole("status");

    await act(async () => {
      fireEvent.click(button);
    });

    expect(button.getAttribute("aria-label")).toBe("Copied");
    act(() => {
      rafCallbacks.shift()?.(16);
    });
    expect(politeRegion.textContent).toBe("Copied");

    // Clicking a second time while still in copied state clears and re-announces.
    await act(async () => {
      fireEvent.click(button);
    });
    expect(politeRegion.textContent).toBe("");
    act(() => {
      rafCallbacks.shift()?.(32);
    });
    expect(politeRegion.textContent).toBe("Copied");
  });
});

describe("ConversationSearchButton", () => {
  it("announces searching, match count, empty results, and errors without stealing focus", async () => {
    vi.useFakeTimers();
    vi.spyOn(window, "requestAnimationFrame").mockImplementation((cb) => {
      cb(16);
      return 1;
    });

    apiMock.get.mockResolvedValueOnce([
      {
        conversationId: "c1",
        messageId: "m1",
        title: "First chat",
        snippet: "Hello [world]",
        updateAt: Date.now(),
      },
    ]);

    render(
      <LiveAnnouncerProvider>
        <ConversationSearchButton onSelect={vi.fn()} />
      </LiveAnnouncerProvider>,
    );

    fireEvent.click(screen.getByRole("button", { name: "Search conversations" }));
    const searchInput = screen.getByPlaceholderText("Search message content...");
    searchInput.focus();

    fireEvent.change(searchInput, { target: { value: "world" } });

    await act(async () => {
      await vi.advanceTimersByTimeAsync(250);
    });

    expect(screen.getByRole("status").textContent).toBe("1 matching results found");
    expect(document.activeElement).toBe(searchInput);

    // Empty results
    apiMock.get.mockResolvedValueOnce([]);
    fireEvent.change(searchInput, { target: { value: "none" } });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(250);
    });
    expect(screen.getByRole("status").textContent).toBe("No matching messages found");

    // Search error
    apiMock.get.mockRejectedValueOnce(new Error("Network offline"));
    fireEvent.change(searchInput, { target: { value: "fail" } });
    await act(async () => {
      await vi.advanceTimersByTimeAsync(250);
    });
    expect(screen.getByRole("alert").textContent).toBe("Network offline");
    expect(document.activeElement).toBe(searchInput);
  });
});

describe("ConversationSidebar", () => {
  it("announces loading/empty states politely and renders list error with role=alert", () => {
    vi.spyOn(window, "requestAnimationFrame").mockImplementation((cb) => {
      cb(16);
      return 1;
    });

    const baseProps = {
      conversations: [],
      activeId: null,
      loading: true,
      error: null as string | null,
      hasMore: false,
      loadMore: vi.fn(),
      userName: "User",
      assistants: [],
      assistantTags: [],
      currentAssistantId: null,
      onSelect: vi.fn(),
      onAssistantChange: vi.fn(),
      onPin: vi.fn(),
      onRegenerateTitle: vi.fn(),
      onMoveToAssistant: vi.fn(),
      onUpdateTitle: vi.fn(),
      onDelete: vi.fn(),
      onCreateConversation: vi.fn(),
    };

    const { rerender } = render(
      <ThemeProvider defaultTheme="light">
        <LiveAnnouncerProvider>
          <SidebarProvider>
            <ConversationSidebar {...baseProps} />
          </SidebarProvider>
        </LiveAnnouncerProvider>
      </ThemeProvider>,
    );

    const politeRegion = document.querySelector('[data-slot="live-announcer-polite"]');
    expect(politeRegion?.textContent).toBe("Loading...");

    rerender(
      <ThemeProvider defaultTheme="light">
        <LiveAnnouncerProvider>
          <SidebarProvider>
            <ConversationSidebar {...baseProps} loading={false} />
          </SidebarProvider>
        </LiveAnnouncerProvider>
      </ThemeProvider>,
    );
    expect(politeRegion?.textContent).toBe("No conversations yet");

    rerender(
      <ThemeProvider defaultTheme="light">
        <LiveAnnouncerProvider>
          <SidebarProvider>
            <ConversationSidebar {...baseProps} loading={false} error="Failed to load list" />
          </SidebarProvider>
        </LiveAnnouncerProvider>
      </ThemeProvider>,
    );
    const listAlert = document.querySelector('[data-slot="alert"][role="alert"]');
    expect(listAlert?.textContent).toBe("Failed to load list");
  });

  it("renders assistant switchError in ConversationSidebar with role=alert", async () => {
    const onAssistantChange = vi.fn().mockRejectedValueOnce(new Error("Switch denied"));

    render(
      <ThemeProvider defaultTheme="light">
        <LiveAnnouncerProvider>
          <SidebarProvider>
            <ConversationSidebar
              conversations={[]}
              activeId={null}
              loading={false}
              error={null}
              hasMore={false}
              loadMore={vi.fn()}
              userName="User"
              assistants={[
                { id: "a1", name: "Alpha", tags: [] },
                { id: "a2", name: "Beta", tags: [] },
              ]}
              assistantTags={[]}
              currentAssistantId="a1"
              onSelect={vi.fn()}
              onAssistantChange={onAssistantChange}
              onPin={vi.fn()}
              onRegenerateTitle={vi.fn()}
              onMoveToAssistant={vi.fn()}
              onUpdateTitle={vi.fn()}
              onDelete={vi.fn()}
              onCreateConversation={vi.fn()}
            />
          </SidebarProvider>
        </LiveAnnouncerProvider>
      </ThemeProvider>,
    );

    fireEvent.click(screen.getByRole("button", { name: /Alpha/i }));
    await act(async () => {
      fireEvent.click(screen.getByRole("button", { name: /Beta/i }));
    });

    const switchAlert = document.querySelector('[data-slot="alert"][role="alert"]');
    expect(switchAlert?.textContent).toBe("Switch denied");
    expect(switchAlert?.getAttribute("aria-atomic")).toBe("true");
  });
});

describe("Media parts, InfiniteScrollArea, WorkbenchHost, and HydrateFallback", () => {
  it("exposes role=status while loading image and role=alert on image/audio/video error", () => {
    const { container } = render(
      <div>
        <ImagePart url="https://example.com/a.png" />
        <AudioPart url="https://example.com/a.mp3" />
        <VideoPart url="https://example.com/a.mp4" />
      </div>,
    );

    const imgStatus = screen.getByRole("status");
    expect(imgStatus.getAttribute("aria-live")).toBe("polite");
    expect(imgStatus.textContent).toContain("Loading image...");

    const img = container.querySelector("img");
    const audio = container.querySelector("audio");
    const video = container.querySelector("video");
    expect(img).not.toBeNull();
    expect(audio).not.toBeNull();
    expect(video).not.toBeNull();

    fireEvent.error(img!);
    fireEvent.error(audio!);
    fireEvent.error(video!);

    const alerts = screen.getAllByRole("alert");
    expect(alerts).toHaveLength(3);
    for (const alert of alerts) {
      expect(alert.getAttribute("aria-atomic")).toBe("true");
      expect(alert.textContent?.trim().length).toBeGreaterThan(0);
    }
  });

  it("renders InfiniteScrollArea default loader with role=status and aria-live=polite", () => {
    render(
      <InfiniteScrollArea dataLength={1} next={vi.fn()} hasMore={true}>
        <div>Item 1</div>
      </InfiniteScrollArea>,
    );

    const status = screen.getByRole("status");
    expect(status.getAttribute("aria-live")).toBe("polite");
    expect(status.textContent).toBe("Loading more...");
  });

  it("renders Mermaid WorkbenchHost srcDoc with persistent role=alert and no display:none toggling", () => {
    const { container } = render(
      <WorkbenchHost
        panel={{
          type: "code-preview",
          title: "Mermaid preview",
          payload: { language: "mermaid", code: "graph TD; A-->B;" },
        }}
        onClose={vi.fn()}
      />,
    );

    const iframe = container.querySelector("iframe");
    expect(iframe).not.toBeNull();
    const srcDoc = iframe?.getAttribute("srcdoc") ?? "";
    expect(srcDoc).toContain(
      '<pre id="error" role="alert" aria-live="assertive" aria-atomic="true"></pre>',
    );
    expect(srcDoc).not.toContain("display: none");
    expect(srcDoc).not.toContain('errorEl.style.display = "block"');
  });

  it("renders HydrateFallback with role=status, sr-only loading label, and aria-hidden animated dots", () => {
    const { container } = render(<HydrateFallback />);

    const status = screen.getByRole("status");
    expect(status.getAttribute("aria-live")).toBe("polite");
    expect(status.textContent?.trim()).toBe("Loading...");

    const srLabel = container.querySelector(".sr-only");
    expect(srLabel?.textContent).toBe("Loading...");

    const dotsContainer = container.querySelector('[aria-hidden="true"]');
    expect(dotsContainer).not.toBeNull();
  });
});
