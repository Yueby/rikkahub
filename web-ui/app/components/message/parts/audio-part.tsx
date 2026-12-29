import * as React from "react";
import { AudioLines, VolumeX } from "lucide-react";
import { useTranslation } from "react-i18next";

import { resolveFileUrl } from "~/lib/files";

interface AudioPartProps {
  url: string;
  transcript?: string;
  title?: string;
}

export function AudioPart({ url, transcript, title }: AudioPartProps) {
  const { t } = useTranslation("message");
  const [error, setError] = React.useState(false);

  if (!url) return null;

  const audioUrl = resolveFileUrl(url);
  const audioLabel = title?.trim() || t("media_part.audio_attachment_label");
  const trimmedTranscript = transcript?.trim();

  if (error) {
    return (
      <div
        role="alert"
        aria-atomic="true"
        className="flex items-center gap-2 rounded-md border border-destructive/50 bg-destructive/10 px-3 py-2 text-sm text-destructive"
      >
        <VolumeX aria-hidden="true" className="h-4 w-4" />
        <span>{t("media_part.audio_load_failed", { url: audioUrl })}</span>
      </div>
    );
  }

  return (
    <div className="my-2 max-w-md space-y-2 rounded-xl border border-muted bg-card p-3">
      <audio
        aria-label={audioLabel}
        className="w-full"
        controls
        onError={() => setError(true)}
        preload="metadata"
        src={audioUrl}
      />
      <a
        className="text-muted-foreground inline-flex items-center gap-1 text-xs hover:underline"
        href={audioUrl}
        rel="noreferrer"
        target="_blank"
      >
        <AudioLines aria-hidden="true" className="h-3.5 w-3.5" />
        {t("media_part.open_audio_in_new_window")}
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
