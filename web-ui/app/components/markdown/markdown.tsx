import * as React from "react";
import { useTranslation } from "react-i18next";
import { Streamdown } from "streamdown";
import { cjk } from "@streamdown/cjk";
import remarkGfm from "remark-gfm";
import remarkMath from "remark-math";
import rehypeKatex from "rehype-katex";
import rehypeRaw from "rehype-raw";
import { cn } from "~/lib/utils";
import { getCodePreviewLanguage } from "~/components/workbench/code-preview-language";
import { useOptionalWorkbench } from "~/components/workbench/workbench-context";
import { useSettingsStore } from "~/stores";
import { CodeBlock } from "./code-block";
import "katex/dist/katex.min.css";
// mhchem 扩展: 支持 \ce{} 等化学公式语法
import "katex/dist/contrib/mhchem.mjs";
import "./markdown.css";
import "streamdown/styles.css";

type StreamdownProps = React.ComponentProps<typeof Streamdown>;
type RehypePlugins = StreamdownProps["rehypePlugins"];
type StreamdownComponents = NonNullable<StreamdownProps["components"]>;

const REMARK_PLUGINS = [remarkGfm, remarkMath];
const STREAMDOWN_PLUGINS: StreamdownProps["plugins"] = { cjk };
const STREAMDOWN_ANIMATED: StreamdownProps["animated"] = {
  animation: "fadeIn",
  sep: "word",
  duration: 150,
};
const STREAMDOWN_CONTROLS: StreamdownProps["controls"] = {
  code: false,
  mermaid: false,
};

interface MarkdownRenderContextValue {
  showLineNumbers: boolean;
  wrapLines: boolean;
  onPreviewCode?: (language: string, code: string) => void;
  onClickCitation?: (id: string) => void;
}

const MarkdownRenderContext = React.createContext<MarkdownRenderContextValue>({
  showLineNumbers: false,
  wrapLines: false,
});

// Regex patterns for preprocessing
const INLINE_LATEX_REGEX = /\\\((.+?)\\\)/g;
const BLOCK_LATEX_REGEX = /\\\[(.+?)\\\]/gs;
const CODE_BLOCK_REGEX = /```[\s\S]*?```|`[^`\n]*`/g;

// Preprocess markdown content
function preProcess(content: string): string {
  // Find all code block positions
  const codeBlocks: { start: number; end: number }[] = [];
  let match;
  const codeBlockRegex = new RegExp(CODE_BLOCK_REGEX.source, "g");
  while ((match = codeBlockRegex.exec(content)) !== null) {
    codeBlocks.push({ start: match.index, end: match.index + match[0].length });
  }

  // Check if position is inside a code block
  const isInCodeBlock = (position: number): boolean => {
    return codeBlocks.some((range) => position >= range.start && position < range.end);
  };

  // Replace inline formulas \( ... \) to $ ... $, skip code blocks
  let result = content.replace(
    new RegExp(INLINE_LATEX_REGEX.source, "g"),
    (match, group1, offset) => {
      if (isInCodeBlock(offset)) {
        return match;
      }
      return `$${group1}$`;
    },
  );

  // Replace block formulas \[ ... \] to $$ ... $$, skip code blocks
  result = result.replace(new RegExp(BLOCK_LATEX_REGEX.source, "gs"), (match, group1, offset) => {
    if (isInCodeBlock(offset)) {
      return match;
    }
    return `$$${group1}$$`;
  });

  return result;
}

type MarkdownProps = {
  content: string;
  className?: string;
  onClickCitation?: (id: string) => void;
  allowCodePreview?: boolean;
  isAnimating?: boolean;
};

function getNodeText(node: React.ReactNode): string {
  if (node == null || typeof node === "boolean") return "";
  if (typeof node === "string" || typeof node === "number") return String(node);
  if (Array.isArray(node)) return node.map(getNodeText).join("");
  if (React.isValidElement<{ children?: React.ReactNode }>(node)) {
    return getNodeText(node.props.children);
  }
  return "";
}

const MarkdownPre: StreamdownComponents["pre"] = ({ children }) => <>{children}</>;

const MarkdownCode: StreamdownComponents["code"] = ({ className, children, ...props }) => {
  const { showLineNumbers, wrapLines, onPreviewCode } = React.useContext(MarkdownRenderContext);
  const isMathInline = className?.includes("math-inline") ?? false;
  const isMathDisplay = className?.includes("math-display") ?? false;
  const match = isMathDisplay ? ["", "latex"] : /language-([A-Za-z0-9_-]+)/.exec(className || "");
  const code = String(children).replace(/\n$/, "");
  const isBlock = code.includes("\n");
  const language = match?.[1] || "";

  const handlePreview = React.useCallback(() => {
    onPreviewCode?.(language, code);
  }, [code, language, onPreviewCode]);

  // 未启用 KaTeX 时 remark-math 输出的公式节点：行内公式按行内代码显示，块级公式按 latex 代码块显示
  if (isMathInline) {
    return (
      <code className="inline-code" {...props}>
        {children}
      </code>
    );
  }

  if (match || isBlock) {
    return (
      <CodeBlock
        language={language}
        code={code}
        showLineNumbers={showLineNumbers}
        wrapLines={wrapLines}
        onPreview={onPreviewCode ? handlePreview : undefined}
      />
    );
  }

  return (
    <code className="inline-code" {...props}>
      {children}
    </code>
  );
};

const MarkdownLink: StreamdownComponents["a"] = ({ href, children, ...props }) => {
  const { onClickCitation } = React.useContext(MarkdownRenderContext);
  const childText = getNodeText(children).trim();

  // Citation format: [citation,domain](id)
  if (childText.startsWith("citation,")) {
    const domain = childText.substring("citation,".length);
    const id = (href || "").trim();

    if (id.length === 6) {
      return (
        <span className="citation-badge" onClick={() => onClickCitation?.(id)} title={domain}>
          {domain}
        </span>
      );
    }

    if (href) {
      return (
        <a
          className="citation-badge"
          href={href}
          target="_blank"
          rel="noopener noreferrer"
          title={domain}
          {...props}
        >
          {domain}
        </a>
      );
    }
  }

  return (
    <a href={href} target="_blank" rel="noopener noreferrer" {...props}>
      {children}
    </a>
  );
};

const STREAMDOWN_COMPONENTS: StreamdownComponents = {
  pre: MarkdownPre,
  code: MarkdownCode,
  a: MarkdownLink,
};

const Markdown = React.memo(function Markdown({
  content,
  className,
  onClickCitation,
  allowCodePreview = true,
  isAnimating = false,
}: MarkdownProps) {
  const { t } = useTranslation("markdown");
  const workbench = useOptionalWorkbench();
  const openWorkbenchPanel = workbench?.openPanel;
  // 与 App 端一致：关闭 LaTeX 渲染时仍解析公式语法，但不交给 KaTeX，而是以等宽字体显示源码
  const enableLatex = useSettingsStore(
    (state) => state.settings?.displaySetting?.enableLatexRendering ?? true,
  );
  const showLineNumbers = useSettingsStore(
    (state) => state.settings?.displaySetting?.showLineNumbers ?? false,
  );
  const wrapLines = useSettingsStore(
    (state) => state.settings?.displaySetting?.codeBlockAutoWrap ?? false,
  );
  const rehypePlugins = React.useMemo<RehypePlugins>(
    () => (enableLatex ? [[rehypeKatex, { trust: true, strict: false }], rehypeRaw] : [rehypeRaw]),
    [enableLatex],
  );
  const processedContent = React.useMemo(() => preProcess(content), [content]);

  const onClickCitationRef = React.useRef(onClickCitation);
  React.useEffect(() => {
    onClickCitationRef.current = onClickCitation;
  }, [onClickCitation]);
  const handleClickCitation = React.useCallback((id: string) => {
    onClickCitationRef.current?.(id);
  }, []);

  const handlePreviewCode = React.useCallback(
    (language: string, code: string) => {
      if (!allowCodePreview || !openWorkbenchPanel) return;

      const previewLanguage = getCodePreviewLanguage(language);
      if (!previewLanguage) return;

      openWorkbenchPanel({
        type: "code-preview",
        title: t("markdown.code_preview_title", {
          language: previewLanguage.toUpperCase(),
        }),
        payload: {
          language: previewLanguage,
          code,
        },
      });
    },
    [allowCodePreview, openWorkbenchPanel, t],
  );

  const onPreviewCode = allowCodePreview && openWorkbenchPanel ? handlePreviewCode : undefined;

  const renderContextValue = React.useMemo<MarkdownRenderContextValue>(
    () => ({
      showLineNumbers,
      wrapLines,
      onPreviewCode,
      onClickCitation: handleClickCitation,
    }),
    [handleClickCitation, onPreviewCode, showLineNumbers, wrapLines],
  );

  return (
    <div className={cn("markdown", className)}>
      <MarkdownRenderContext.Provider value={renderContextValue}>
        <Streamdown
          key={enableLatex ? "latex" : "raw"}
          remarkPlugins={REMARK_PLUGINS}
          rehypePlugins={rehypePlugins}
          plugins={STREAMDOWN_PLUGINS}
          animated={STREAMDOWN_ANIMATED}
          isAnimating={isAnimating}
          controls={STREAMDOWN_CONTROLS}
          components={STREAMDOWN_COMPONENTS}
        >
          {processedContent}
        </Streamdown>
      </MarkdownRenderContext.Provider>
    </div>
  );
});

Markdown.displayName = "Markdown";

export default Markdown;
