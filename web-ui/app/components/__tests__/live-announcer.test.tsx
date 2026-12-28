import { act, cleanup, fireEvent, render, screen } from "@testing-library/react";
import { afterEach, describe, expect, it, vi } from "vitest";

import { LiveAnnouncerProvider, useLiveAnnouncer } from "~/components/live-announcer";
import { PickerErrorAlert } from "~/components/input/picker-error-alert";
import { Alert, AlertDescription, AlertTitle } from "~/components/ui/alert";

afterEach(() => {
  cleanup();
  vi.restoreAllMocks();
});

function AnnouncerHarness() {
  const { announce, clear } = useLiveAnnouncer();
  return (
    <div>
      <button type="button" onClick={() => announce("Copied", "polite")}>
        Announce polite
      </button>
      <button type="button" onClick={() => announce("Unlock failed", "assertive")}>
        Announce assertive
      </button>
      <button type="button" onClick={() => clear()}>
        Clear
      </button>
    </div>
  );
}

describe("LiveAnnouncerProvider", () => {
  it("renders persistent polite and assertive sr-only live regions", () => {
    render(
      <LiveAnnouncerProvider>
        <div>Content</div>
      </LiveAnnouncerProvider>,
    );

    const politeRegion = screen.getByRole("status");
    const assertiveRegion = screen.getByRole("alert");

    expect(politeRegion.getAttribute("aria-live")).toBe("polite");
    expect(politeRegion.getAttribute("aria-atomic")).toBe("true");
    expect(politeRegion.className).toContain("sr-only");

    expect(assertiveRegion.getAttribute("aria-live")).toBe("assertive");
    expect(assertiveRegion.getAttribute("aria-atomic")).toBe("true");
    expect(assertiveRegion.className).toContain("sr-only");
  });

  it("clears and rewrites text on next animation frame for repeated identical messages", () => {
    const rafCallbacks: FrameRequestCallback[] = [];
    vi.spyOn(window, "requestAnimationFrame").mockImplementation((cb) => {
      rafCallbacks.push(cb);
      return rafCallbacks.length;
    });
    vi.spyOn(window, "cancelAnimationFrame").mockImplementation(() => {});

    render(
      <LiveAnnouncerProvider>
        <AnnouncerHarness />
      </LiveAnnouncerProvider>,
    );

    const politeRegion = screen.getByRole("status");
    const politeButton = screen.getByRole("button", { name: "Announce polite" });

    fireEvent.click(politeButton);
    expect(politeRegion.textContent).toBe("");
    expect(rafCallbacks).toHaveLength(1);

    act(() => {
      rafCallbacks[0]?.(16);
    });
    expect(politeRegion.textContent).toBe("Copied");

    // Second identical announcement clears first, then rewrites on next frame.
    fireEvent.click(politeButton);
    expect(politeRegion.textContent).toBe("");
    expect(rafCallbacks).toHaveLength(2);

    act(() => {
      rafCallbacks[1]?.(32);
    });
    expect(politeRegion.textContent).toBe("Copied");
  });

  it("updates assertive live region independently", () => {
    const rafCallbacks: FrameRequestCallback[] = [];
    vi.spyOn(window, "requestAnimationFrame").mockImplementation((cb) => {
      rafCallbacks.push(cb);
      return rafCallbacks.length;
    });

    render(
      <LiveAnnouncerProvider>
        <AnnouncerHarness />
      </LiveAnnouncerProvider>,
    );

    fireEvent.click(screen.getByRole("button", { name: "Announce assertive" }));
    act(() => {
      rafCallbacks[0]?.(16);
    });

    expect(screen.getByRole("alert").textContent).toBe("Unlock failed");
    expect(screen.getByRole("status").textContent).toBe("");
  });
});

describe("Alert and PickerErrorAlert", () => {
  it("uses role=status for default informational Alert and role=alert for destructive Alert", () => {
    render(
      <div>
        <Alert>
          <AlertTitle>Info</AlertTitle>
          <AlertDescription>Saved</AlertDescription>
        </Alert>
        <Alert variant="destructive" size="compact">
          Something failed
        </Alert>
      </div>,
    );

    const statusAlert = screen.getByRole("status");
    expect(statusAlert.getAttribute("aria-atomic")).toBe("true");
    expect(statusAlert.textContent).toContain("Saved");

    const destructiveAlert = screen.getByRole("alert");
    expect(destructiveAlert.getAttribute("aria-atomic")).toBe("true");
    expect(destructiveAlert.textContent).toBe("Something failed");
  });

  it("renders PickerErrorAlert with role=alert and aria-atomic=true when error is present", () => {
    const { rerender } = render(<PickerErrorAlert error={null} />);
    expect(screen.queryByRole("alert")).toBeNull();

    rerender(<PickerErrorAlert error="Failed to update MCP server" />);
    const alert = screen.getByRole("alert");
    expect(alert.getAttribute("aria-atomic")).toBe("true");
    expect(alert.textContent).toBe("Failed to update MCP server");
  });
});
