import * as React from "react";

export type AnnouncementPoliteness = "polite" | "assertive";

export interface LiveAnnouncerContextValue {
  announce: (message: string, politeness?: AnnouncementPoliteness) => void;
  clear: (politeness?: AnnouncementPoliteness) => void;
}

const noop = () => {};

const defaultContextValue: LiveAnnouncerContextValue = {
  announce: noop,
  clear: noop,
};

const LiveAnnouncerContext = React.createContext<LiveAnnouncerContextValue>(defaultContextValue);

export function LiveAnnouncerProvider({ children }: { children: React.ReactNode }) {
  const [politeMessage, setPoliteMessage] = React.useState("");
  const [assertiveMessage, setAssertiveMessage] = React.useState("");
  const politeRafRef = React.useRef<number | null>(null);
  const assertiveRafRef = React.useRef<number | null>(null);

  const cancelPending = React.useCallback((politeness: AnnouncementPoliteness) => {
    const ref = politeness === "assertive" ? assertiveRafRef : politeRafRef;
    if (ref.current !== null) {
      window.cancelAnimationFrame(ref.current);
      ref.current = null;
    }
  }, []);

  const clear = React.useCallback(
    (politeness?: AnnouncementPoliteness) => {
      if (!politeness || politeness === "polite") {
        cancelPending("polite");
        setPoliteMessage("");
      }
      if (!politeness || politeness === "assertive") {
        cancelPending("assertive");
        setAssertiveMessage("");
      }
    },
    [cancelPending],
  );

  const announce = React.useCallback(
    (message: string, politeness: AnnouncementPoliteness = "polite") => {
      const normalized = message.trim();
      if (!normalized) {
        return;
      }

      cancelPending(politeness);

      const setMessage = politeness === "assertive" ? setAssertiveMessage : setPoliteMessage;
      const rafRef = politeness === "assertive" ? assertiveRafRef : politeRafRef;

      setMessage("");
      rafRef.current = window.requestAnimationFrame(() => {
        rafRef.current = null;
        setMessage(normalized);
      });
    },
    [cancelPending],
  );

  React.useEffect(
    () => () => {
      cancelPending("polite");
      cancelPending("assertive");
    },
    [cancelPending],
  );

  const value = React.useMemo<LiveAnnouncerContextValue>(
    () => ({ announce, clear }),
    [announce, clear],
  );

  return (
    <LiveAnnouncerContext.Provider value={value}>
      {children}
      <div
        className="sr-only"
        data-slot="live-announcer-polite"
        role="status"
        aria-live="polite"
        aria-atomic="true"
      >
        {politeMessage}
      </div>
      <div
        className="sr-only"
        data-slot="live-announcer-assertive"
        role="alert"
        aria-live="assertive"
        aria-atomic="true"
      >
        {assertiveMessage}
      </div>
    </LiveAnnouncerContext.Provider>
  );
}

export function useLiveAnnouncer(): LiveAnnouncerContextValue {
  return React.useContext(LiveAnnouncerContext);
}
