import * as React from "react";
import { useTranslation } from "react-i18next";
import { Streamdown } from "streamdown";
import { cjk } from "@streamdown/cjk";
import remarkGfm from "remark-gfm";
import remarkMath from "remark-math";
import rehypeKatex from "rehype-katex";
import rehypeRaw from "rehype-raw";
import rehypeSanitize, { defaultSchema } from "rehype-sanitize";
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

type RehypePlugins = React.ComponentProps<typeof Streamdown>["rehypePlugins"];
type SanitizeSchema = NonNullable<Parameters<typeof rehypeSanitize>[0]>;

const REMARK_PLUGINS = [remarkGfm, remarkMath];

const ALLOWED_LINK_PROTOCOLS = new Set(["http:", "https:", "mailto:"]);
const SAFE_INLINE_STYLE_REGEX =
  /^(?!.*(?:url\s*\(|expression\s*\(|@import|behavior\s*:|-moz-binding)).*$/i;
const SAFE_CLASS_TOKEN_REGEX = /^[A-Za-z0-9_-]+$/;

const KATEX_MATHML_TAGS = [
  "math",
  "semantics",
  "mrow",
  "mi",
  "mn",
  "mo",
  "ms",
  "mtext",
  "mspace",
  "msup",
  "msub",
  "msubsup",
  "mfrac",
  "msqrt",
  "mroot",
  "mover",
  "munder",
  "munderover",
  "mtable",
  "mtr",
  "mtd",
  "mpadded",
  "mphantom",
  "mstyle",
  "menclose",
  "annotation",
];

const KATEX_SVG_TAGS = ["svg", "path", "line", "rect", "g"];

const SANITIZE_SCHEMA: SanitizeSchema = {
  ...defaultSchema,
  strip: [...(defaultSchema.strip ?? []), "style"],
  tagNames: [...(defaultSchema.tagNames ?? []), ...KATEX_MATHML_TAGS, ...KATEX_SVG_TAGS],
  protocols: {
    ...defaultSchema.protocols,
    href: ["http", "https", "mailto"],
  },
  attributes: {
    ...defaultSchema.attributes,
    code: [["className", /^language-./, "math-inline", "math-display"]],
    span: [
      ...(defaultSchema.attributes?.span ?? []),
      "ariaHidden",
      ["className", SAFE_CLASS_TOKEN_REGEX],
      ["style", SAFE_INLINE_STYLE_REGEX],
    ],
    math: ["xmlns", "display"],
    annotation: ["encoding"],
    mo: [
      "fence",
      "form",
      "lspace",
      "rspace",
      "stretchy",
      "symmetric",
      "maxsize",
      "minsize",
      "movablelimits",
      "accent",
      "separator",
    ],
    mi: ["mathvariant"],
    mn: ["mathvariant"],
    mtext: ["mathvariant"],
    ms: ["mathvariant"],
    mspace: ["width", "height", "depth"],
    mpadded: ["width", "height", "depth", "lspace", "voffset"],
    mstyle: ["displaystyle", "scriptlevel", "mathcolor", "mathbackground", "mathvariant"],
    mfrac: ["linethickness"],
    mtable: ["columnalign", "rowalign", "columnspacing", "rowspacing"],
    mtd: ["columnalign", "rowalign", "columnspan", "rowspan"],
    menclose: ["notation"],
    svg: [
      "xmlns",
      "width",
      "height",
      "viewBox",
      "preserveAspectRatio",
      "focusable",
      "ariaHidden",
      ["style", SAFE_INLINE_STYLE_REGEX],
    ],
    path: ["d"],
    line: ["x1", "y1", "x2", "y2", "strokeWidth"],
    rect: ["x", "y", "width", "height"],
  },
};

function hasControlChar(value: string): boolean {
  for (let i = 0; i < value.length; i++) {
    const code = value.charCodeAt(i);
    if (code <= 0x1f || code === 0x7f) {
      return true;
    }
  }
  return false;
}

export function getSafeHref(href?: string): string | undefined {
  if (!href) return undefined;
  const trimmed = href.trim();
  if (!trimmed) return undefined;

  // 拒绝包含 ASCII 控制字符的 URL（防止通过制表符/换行符绕过协议校验）
  if (hasControlChar(trimmed)) {
    return undefined;
  }

  // 拒绝协议相对 URL（如 //evil.com）和反斜杠开头路径
  if (trimmed.startsWith("//") || trimmed.startsWith("\\")) {
    return undefined;
  }

  // 允许页内锚点与显式相对路径
  if (
    trimmed.startsWith("#") ||
    trimmed.startsWith("/") ||
    trimmed.startsWith("./") ||
    trimmed.startsWith("../")
  ) {
    return trimmed;
  }

  try {
    const parsed = new URL(trimmed, "https://example.invalid");
    if (!ALLOWED_LINK_PROTOCOLS.has(parsed.protocol)) {
      return undefined;
    }
    return trimmed;
  } catch {
    return undefined;
  }
}

export function createRehypePlugins(enableLatex: boolean): RehypePlugins {
  return enableLatex
    ? [rehypeRaw, [rehypeKatex, { trust: false, strict: false }], [rehypeSanitize, SANITIZE_SCHEMA]]
    : [rehypeRaw, [rehypeSanitize, SANITIZE_SCHEMA]];
}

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

export default function Markdown({
  content,
  className,
  onClickCitation,
  allowCodePreview = true,
  isAnimating = false,
}: MarkdownProps) {
  const { t } = useTranslation("markdown");
  const workbench = useOptionalWorkbench();
  const displaySetting = useSettingsStore((state) => state.settings?.displaySetting);
  // 与 App 端一致：关闭 LaTeX 渲染时仍解析公式语法，但不交给 KaTeX，而是以等宽字体显示源码
  const enableLatex = displaySetting?.enableLatexRendering ?? true;
  const rehypePlugins = React.useMemo<RehypePlugins>(
    () => createRehypePlugins(enableLatex),
    [enableLatex],
  );
  const processedContent = React.useMemo(() => preProcess(content), [content]);
  const handlePreviewCode = React.useCallback(
    (language: string, code: string) => {
      if (!allowCodePreview || !workbench) return;

      const previewLanguage = getCodePreviewLanguage(language);
      if (!previewLanguage) return;

      workbench.openPanel({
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
    [allowCodePreview, t, workbench],
  );

  return (
    <div className={cn("markdown", className)}>
      <Streamdown
        remarkPlugins={REMARK_PLUGINS}
        rehypePlugins={rehypePlugins}
        plugins={{ cjk: cjk }}
        animated={{ animation: "fadeIn", sep: "word", duration: 150 }}
        isAnimating={isAnimating}
        controls={{ code: false, mermaid: false }}
        components={{
          pre: ({ children }) => <>{children}</>,
          code: ({ className, children, ...props }) => {
            // 未启用 KaTeX 时 remark-math 输出的公式节点：行内公式按行内代码显示，块级公式按 latex 代码块显示
            if (className?.includes("math-inline")) {
              return (
                <code className="inline-code" {...props}>
                  {children}
                </code>
              );
            }
            const isMathDisplay = className?.includes("math-display") ?? false;
            const match = isMathDisplay
              ? ["", "latex"]
              : /language-([A-Za-z0-9_-]+)/.exec(className || "");
            const code = String(children).replace(/\n$/, "");
            const isBlock = code.includes("\n");

            if (match || isBlock) {
              const language = match?.[1] || "";
              return (
                <CodeBlock
                  language={language}
                  code={code}
                  showLineNumbers={displaySetting?.showLineNumbers ?? false}
                  wrapLines={displaySetting?.codeBlockAutoWrap ?? false}
                  onPreview={
                    allowCodePreview && workbench
                      ? () => {
                          handlePreviewCode(language, code);
                        }
                      : undefined
                  }
                />
              );
            }

            return (
              <code className="inline-code" {...props}>
                {children}
              </code>
            );
          },
          a: ({ href, children, ...props }) => {
            const childText = getNodeText(children).trim();

            // Citation format: [citation,domain](id)
            if (childText.startsWith("citation,")) {
              const domain = childText.substring("citation,".length);
              const id = (href || "").trim();

              if (id.length === 6) {
                return (
                  <button
                    type="button"
                    className="citation-badge"
                    onClick={() => onClickCitation?.(id)}
                    title={domain}
                  >
                    {domain}
                  </button>
                );
              }

              const safeCitationHref = getSafeHref(href);
              if (safeCitationHref) {
                return (
                  <a
                    className="citation-badge"
                    href={safeCitationHref}
                    target="_blank"
                    rel="noopener noreferrer"
                    title={domain}
                    {...props}
                  >
                    {domain}
                  </a>
                );
              }

              return (
                <span className="citation-badge" title={domain}>
                  {domain}
                </span>
              );
            }

            const safeHref = getSafeHref(href);
            if (!safeHref) {
              return <span>{children}</span>;
            }

            return (
              <a href={safeHref} target="_blank" rel="noopener noreferrer" {...props}>
                {children}
              </a>
            );
          },
        }}
      >
        {processedContent}
      </Streamdown>
    </div>
  );
}
