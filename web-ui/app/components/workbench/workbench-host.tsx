import * as React from "react";
import { useTranslation } from "react-i18next";

import { X } from "lucide-react";

import Markdown from "~/components/markdown/markdown";
import { Button } from "~/components/ui/button";
import { Tabs, TabsContent, TabsList, TabsTrigger } from "~/components/ui/tabs";
import { cn } from "~/lib/utils";

import { buildCodePreviewSrcDoc, getCodePreviewSandbox } from "./code-preview-document";
import { getCodePreviewLanguage } from "./code-preview-language";
import type { WorkbenchPanel } from "./workbench-context";

interface WorkbenchHostProps {
  panel: WorkbenchPanel;
  onClose: () => void;
  className?: string;
}

interface WorkbenchPanelRenderer {
  render: (panel: WorkbenchPanel) => React.ReactNode;
}

function readStringField(payload: Record<string, unknown>, key: string): string {
  const value = payload[key];
  return typeof value === "string" ? value : "";
}

function CodePreviewPanel({ panel }: { panel: WorkbenchPanel }) {
  const { t } = useTranslation();

  const language = readStringField(panel.payload, "language");
  const normalizedLanguage = getCodePreviewLanguage(language);
  const code = readStringField(panel.payload, "code");

  const canRenderPreview =
    normalizedLanguage === "html" ||
    normalizedLanguage === "svg" ||
    normalizedLanguage === "markdown" ||
    normalizedLanguage === "mermaid";

  const [mode, setMode] = React.useState<"preview" | "source">(() =>
    canRenderPreview ? "preview" : "source",
  );
  const effectiveMode = canRenderPreview ? mode : "source";

  React.useEffect(() => {
    setMode(canRenderPreview ? "preview" : "source");
  }, [canRenderPreview, panel.payload]);

  const iframeDoc = React.useMemo(
    () => buildCodePreviewSrcDoc(normalizedLanguage, code),
    [code, normalizedLanguage],
  );
  const iframeSandbox = getCodePreviewSandbox(normalizedLanguage);

  return (
    <Tabs
      value={effectiveMode}
      onValueChange={(value) => {
        setMode(value as "preview" | "source");
      }}
      className="flex h-full min-h-0 flex-col gap-0"
    >
      <TabsList className="flex h-auto w-full items-center justify-start gap-2 rounded-none border-b bg-transparent px-3 py-2">
        <TabsTrigger
          value="preview"
          disabled={!canRenderPreview}
          className="h-8 flex-none rounded-md border-0 bg-transparent px-3 text-sm font-medium text-foreground shadow-none hover:bg-accent hover:text-accent-foreground data-[state=active]:bg-secondary data-[state=active]:text-secondary-foreground data-[state=active]:shadow-none"
        >
          {t("workbench.preview")}
        </TabsTrigger>
        <TabsTrigger
          value="source"
          className="h-8 flex-none rounded-md border-0 bg-transparent px-3 text-sm font-medium text-foreground shadow-none hover:bg-accent hover:text-accent-foreground data-[state=active]:bg-secondary data-[state=active]:text-secondary-foreground data-[state=active]:shadow-none"
        >
          {t("workbench.source_code")}
        </TabsTrigger>
      </TabsList>

      {canRenderPreview ? (
        <TabsContent
          value="preview"
          forceMount
          className="mt-0 flex-1 min-h-0 data-[state=inactive]:hidden"
        >
          {normalizedLanguage === "markdown" ? (
            <div className="h-full overflow-auto p-4">
              <Markdown content={code} allowCodePreview={false} />
            </div>
          ) : (
            <iframe
              key={iframeSandbox}
              title={panel.title}
              sandbox={iframeSandbox}
              referrerPolicy="no-referrer"
              srcDoc={iframeDoc}
              className="h-full w-full border-0"
            />
          )}
        </TabsContent>
      ) : (
        <TabsContent value="preview" className="mt-0 flex-1 min-h-0" />
      )}

      <TabsContent value="source" className="mt-0 flex-1 min-h-0">
        <pre className="h-full overflow-auto bg-muted/30 p-4 text-xs">
          {code || t("workbench.empty_content")}
        </pre>
      </TabsContent>
    </Tabs>
  );
}

function UnknownPanel({ panel }: { panel: WorkbenchPanel }) {
  return (
    <div className="h-full overflow-auto p-4">
      <div className="rounded-lg border bg-muted/30 p-3 text-xs">
        <pre>{JSON.stringify(panel.payload, null, 2)}</pre>
      </div>
    </div>
  );
}

const PANEL_RENDERERS: Record<string, WorkbenchPanelRenderer> = {
  "code-preview": {
    render: (panel) => <CodePreviewPanel panel={panel} />,
  },
};

export function WorkbenchHost({ panel, onClose, className }: WorkbenchHostProps) {
  const { t } = useTranslation();
  const titleId = React.useId();
  const renderer = PANEL_RENDERERS[panel.type];

  return (
    <section
      aria-labelledby={titleId}
      className={cn("flex h-full min-h-0 flex-col border-l", className)}
    >
      <div className="flex items-center justify-between gap-2 border-b px-3 py-2">
        <div className="min-w-0">
          <h2 id={titleId} className="truncate font-medium text-sm">
            {panel.title}
          </h2>
          <div className="truncate text-muted-foreground text-xs">
            {t("workbench.type_label", { type: panel.type })}
          </div>
        </div>
        <Button
          aria-label={t("workbench.close_panel")}
          type="button"
          size="icon-sm"
          variant="ghost"
          onClick={onClose}
        >
          <X className="size-4" aria-hidden="true" />
        </Button>
      </div>

      <div className="flex-1 min-h-0">
        {renderer ? renderer.render(panel) : <UnknownPanel panel={panel} />}
      </div>
    </section>
  );
}
