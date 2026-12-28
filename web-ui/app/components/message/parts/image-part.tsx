import * as React from "react";
import { ImageOff } from "lucide-react";
import { useTranslation } from "react-i18next";
import { resolveFileUrl } from "~/lib/files";

interface ImagePartProps {
  url: string;
  alt?: string;
}

export function ImagePart({ url, alt }: ImagePartProps) {
  const { t } = useTranslation("message");
  const [error, setError] = React.useState(false);
  const [loaded, setLoaded] = React.useState(false);
  const imageUrl = resolveFileUrl(url);
  const altText = alt?.trim() || t("media_part.image_attachment_alt");

  if (!url) return null;

  if (error) {
    return (
      <div
        role="alert"
        aria-atomic="true"
        className="flex items-center gap-2 rounded-md border border-destructive/50 bg-destructive/10 px-3 py-2 text-sm text-destructive"
      >
        <ImageOff aria-hidden="true" className="h-4 w-4" />
        <span>Failed to load image: {resolveFileUrl(url)}</span>
      </div>
    );
  }

  return (
    <div className="relative my-2 max-w-md">
      {!loaded && (
        <div
          role="status"
          aria-live="polite"
          className="flex h-48 items-center justify-center rounded-md border border-muted bg-muted/30"
        >
          <div className="text-sm text-muted-foreground">Loading image...</div>
        </div>
      )}
      <img
        src={imageUrl}
        alt={altText}
        className={`rounded-md border border-muted object-contain ${loaded ? "block" : "hidden"}`}
        onLoad={() => setLoaded(true)}
        onError={() => setError(true)}
        style={{ maxHeight: "500px", width: "auto" }}
      />
    </div>
  );
}
