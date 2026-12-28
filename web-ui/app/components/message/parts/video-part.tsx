import * as React from "react";
import { Video, VideoOff } from "lucide-react";
import { useTranslation } from "react-i18next";

import { resolveFileUrl } from "~/lib/files";

interface VideoPartProps {
  url: string;
  captionsUrl?: string;
  captionsLang?: string;
  captionsLabel?: string;
  transcript?: string;
}

export function VideoPart({
  url,
  captionsUrl,
  captionsLang,
  captionsLabel,
  transcript,
}: VideoPartProps) {
  const { t } = useTranslation("message");
  const [error, setError] = React.useState(false);

  if (!url) return null;

  const videoUrl = resolveFileUrl(url);
  const trimmedCaptionsUrl = captionsUrl?.trim();
  const resolvedCaptionsUrl = trimmedCaptionsUrl ? resolveFileUrl(trimmedCaptionsUrl) : undefined;
  const resolvedCaptionsLang = captionsLang?.trim() || undefined;
  const resolvedCaptionsLabel = captionsLabel?.trim() || t("media_part.captions_label");
  const trimmedTranscript = transcript?.trim();

  if (error) {
    return (
      <div
        role="alert"
        aria-atomic="true"
        className="flex items-center gap-2 rounded-md border border-destructive/50 bg-destructive/10 px-3 py-2 text-sm text-destructive"
      >
        <VideoOff aria-hidden="true" className="h-4 w-4" />
        <span>{t("media_part.video_load_failed", { url: videoUrl })}</span>
      </div>
    );
  }

  return (
    <div className="my-2 max-w-md space-y-2">
      <video
        controls
        className="w-full rounded-md border border-muted bg-black/80"
        onError={() => setError(true)}
        preload="metadata"
        src={videoUrl}
      >
        {resolvedCaptionsUrl && (
          <track
            kind="captions"
            label={resolvedCaptionsLabel}
            src={resolvedCaptionsUrl}
            srcLang={resolvedCaptionsLang}
          />
        )}
      </video>
      <a
        className="text-muted-foreground inline-flex items-center gap-1 text-xs hover:underline"
        href={videoUrl}
        rel="noreferrer"
        target="_blank"
      >
        <Video aria-hidden="true" className="h-3.5 w-3.5" />
        {t("media_part.open_video_in_new_window")}
      </a>
      {trimmedTranscript && (
        <details className="rounded-md border border-muted bg-muted/20 px-3 py-2 text-xs text-muted-foreground">
          <summary className="cursor-pointer font-medium text-foreground">
            {t("media_part.transcript_label")}
          </summary>
          <p className="mt-2 whitespace-pre-wrap text-foreground/90">{trimmedTranscript}</p>
        </details>
      )}
    </div>
  );
}
