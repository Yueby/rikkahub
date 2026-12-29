import assert from "node:assert/strict";
import { registerHooks } from "node:module";
import { describe, it } from "node:test";
import * as React from "react";
import { renderToStaticMarkup } from "react-dom/server";
import remarkGfm from "remark-gfm";
import remarkMath from "remark-math";
import { Streamdown } from "streamdown";

registerHooks({
  load(url, context, nextLoad) {
    if (url.endsWith(".css")) {
      return {
        format: "module",
        shortCircuit: true,
        source: "export default {};",
      };
    }
    return nextLoad(url, context);
  },
});

const { default: Markdown, createRehypePlugins, getSafeHref } = await import("./markdown");

describe("getSafeHref", () => {
  it("allows http, https, mailto, anchors, and relative paths", () => {
    assert.equal(getSafeHref("https://example.com/path?a=1#b"), "https://example.com/path?a=1#b");
    assert.equal(getSafeHref("http://localhost:8080/test"), "http://localhost:8080/test");
    assert.equal(getSafeHref("HTTPS://EXAMPLE.COM/UPPER"), "HTTPS://EXAMPLE.COM/UPPER");
    assert.equal(getSafeHref("mailto:user@example.com"), "mailto:user@example.com");
    assert.equal(getSafeHref("#section-1"), "#section-1");
    assert.equal(getSafeHref("/docs/getting-started"), "/docs/getting-started");
    assert.equal(getSafeHref("./local.md"), "./local.md");
    assert.equal(getSafeHref("../parent.md"), "../parent.md");
  });

  it("rejects custom, executable, protocol-relative, and obfuscated schemes", () => {
    assert.equal(getSafeHref(undefined), undefined);
    assert.equal(getSafeHref(""), undefined);
    assert.equal(getSafeHref("   "), undefined);
    assert.equal(getSafeHref("example-scheme:inert-probe"), undefined);
    assert.equal(getSafeHref("javascript:alert(1)"), undefined);
    assert.equal(getSafeHref("  JAVASCRIPT:alert(1)"), undefined);
    assert.equal(getSafeHref("java\tscript:alert(1)"), undefined);
    assert.equal(getSafeHref("java\nscript:alert(1)"), undefined);
    assert.equal(getSafeHref("data:text/html,<script>alert(1)</script>"), undefined);
    assert.equal(getSafeHref("vbscript:msgbox(1)"), undefined);
    assert.equal(getSafeHref("file:///etc/passwd"), undefined);
    assert.equal(getSafeHref("irc://irc.example.com/channel"), undefined);
    assert.equal(getSafeHref("//evil.example/phish"), undefined);
    assert.equal(getSafeHref("\\\\evil.example\\share"), undefined);
  });
});

describe("Markdown sanitization and link protocol validation", () => {
  it("strips raw HTML iframe, custom link schemes, and KaTeX href probes", () => {
    const probeMarkdown = [
      '<iframe src="https://example.invalid/probe" data-probe="raw-html-marker"></iframe>',
      "[probe-link](example-scheme:inert-probe)",
      "$\\href{example-scheme:katex-probe}{katex-link}$",
    ].join("\n\n");

    const html = renderToStaticMarkup(React.createElement(Markdown, { content: probeMarkdown }));

    assert.ok(!html.includes("<iframe"), `Expected <iframe> to be stripped, got: ${html}`);
    assert.ok(
      !html.includes('data-probe="raw-html-marker"'),
      `Expected data-probe attribute to be stripped, got: ${html}`,
    );
    assert.ok(
      !html.includes('href="example-scheme:inert-probe"'),
      `Expected custom link scheme to be stripped, got: ${html}`,
    );
    assert.ok(
      !html.includes('href="example-scheme:katex-probe"'),
      `Expected KaTeX href scheme to be stripped, got: ${html}`,
    );
    assert.ok(html.includes("probe-link"), "Link label should still render as plain text");
  });

  it("strips dangerous raw HTML tags, event handlers, and unsafe protocols", () => {
    const payload = [
      "<script>window.__xss = 1</script>",
      '<object data="https://example.invalid/x.swf"></object>',
      '<img src="https://example.com/a.png" onerror="alert(1)" />',
      '<a href="javascript:alert(1)" onclick="alert(2)">click-me</a>',
      '<span style="background:url(https://example.invalid/leak)">styled</span>',
      "[data-link](data:text/html,probe)",
    ].join("\n\n");

    const html = renderToStaticMarkup(React.createElement(Markdown, { content: payload }));

    assert.ok(!html.includes("<script"), "Expected <script> to be stripped");
    assert.ok(!html.includes("window.__xss"), "Expected <script> body to be stripped");
    assert.ok(!html.includes("<object"), "Expected <object> to be stripped");
    assert.ok(!html.includes("onerror"), "Expected onerror handler to be stripped");
    assert.ok(!html.includes("onclick"), "Expected onclick handler to be stripped");
    assert.ok(!html.includes("javascript:"), "Expected javascript: protocol to be stripped");
    assert.ok(!html.includes("data:text/html"), "Expected data: link protocol to be stripped");
    assert.ok(
      !html.includes("url(https://example.invalid/leak)"),
      "Expected css url() to be stripped",
    );
  });

  it("preserves safe links and citation badges while blocking unsafe citation URLs", () => {
    const content = [
      "[safe-https](https://example.com/docs)",
      "[safe-mailto](mailto:support@example.com)",
      "[citation,example.com](a1b2c3)",
      "[citation,docs.example.com](https://docs.example.com/guide)",
      "[citation,bad.example](javascript:alert(1))",
    ].join("\n\n");

    const html = renderToStaticMarkup(React.createElement(Markdown, { content }));

    assert.ok(html.includes('href="https://example.com/docs"'));
    assert.ok(html.includes('href="mailto:support@example.com"'));
    assert.ok(
      html.includes(
        '<button type="button" class="citation-badge" title="example.com">example.com</button>',
      ),
      `Expected 6-char citation ID to render as interactive badge button, got: ${html}`,
    );
    assert.ok(
      html.includes('class="citation-badge" href="https://docs.example.com/guide"'),
      `Expected valid citation URL to render as citation-badge anchor, got: ${html}`,
    );
    assert.ok(
      html.includes('<span class="citation-badge" title="bad.example">bad.example</span>'),
      `Expected unsafe citation URL to render as plain badge span, got: ${html}`,
    );
    assert.ok(!html.includes("javascript:"));
  });

  it("preserves standard Markdown, GFM tables, fenced code blocks, and KaTeX formulas", () => {
    const content = [
      "## Heading",
      "",
      "| Col A | Col B |",
      "| --- | --- |",
      "| 1 | 2 |",
      "",
      "```ts",
      "const answer = 42;",
      "```",
      "",
      "Inline math $E = mc^2$ and chemistry $\\ce{CO2 + C -> 2 CO}$.",
      "",
      "$$\\frac{-b \\pm \\sqrt{b^2 - 4ac}}{2a}$$",
    ].join("\n");

    const html = renderToStaticMarkup(React.createElement(Markdown, { content }));

    assert.ok(html.includes("<h2"));
    assert.ok(html.includes("<table"));
    assert.ok(html.includes("const"));
    assert.ok(html.includes('class="katex"'), "Expected KaTeX span class to be preserved");
    assert.ok(html.includes("<math"), "Expected MathML <math> element to be preserved");
    assert.ok(html.includes("<mfrac"), "Expected MathML <mfrac> element to be preserved");
    assert.ok(html.includes("<svg"), "Expected KaTeX <svg> radical/arrow to be preserved");
    assert.ok(html.includes("style="), "Expected safe KaTeX inline layout styles to be preserved");
  });

  it("preserves math class names and strips raw HTML when LaTeX rendering is disabled", () => {
    const content = [
      '<iframe src="https://example.invalid/probe" data-probe="raw-html-marker"></iframe>',
      "Inline $E = mc^2$",
      "$$\na^2 + b^2 = c^2\n$$",
    ].join("\n\n");

    const html = renderToStaticMarkup(
      React.createElement(
        Streamdown,
        {
          remarkPlugins: [remarkGfm, remarkMath],
          rehypePlugins: createRehypePlugins(false),
        },
        content,
      ),
    );

    assert.ok(!html.includes("<iframe"), "Expected <iframe> to be stripped when LaTeX is disabled");
    assert.ok(!html.includes('data-probe="raw-html-marker"'));
    assert.ok(
      html.includes("math-inline"),
      "Expected math-inline class to be preserved for fallback",
    );
    assert.ok(html.includes("E = mc^2"));
    assert.ok(
      html.includes("math-display"),
      "Expected math-display class to be preserved for fallback",
    );
    assert.ok(html.includes("a^2 + b^2 = c^2"));
  });
});

describe("Markdown LaTeX '<' truncation regression (#2494)", () => {
  it("renders inline and block LaTeX containing '<' without truncating trailing content when completed (isAnimating=false)", () => {
    const inlineHtml = renderToStaticMarkup(
      React.createElement(Markdown, {
        content: "A $x<y$ B",
        isAnimating: false,
      }),
    );

    assert.ok(inlineHtml.includes('class="katex"'), `Expected KaTeX output, got: ${inlineHtml}`);
    assert.ok(
      inlineHtml.includes("B"),
      `Expected trailing text 'B' not to be truncated, got: ${inlineHtml}`,
    );

    const blockHtml = renderToStaticMarkup(
      React.createElement(Markdown, {
        content: "Before\n\n$$x<y$$\n\nAfter",
        isAnimating: false,
      }),
    );

    assert.ok(blockHtml.includes('class="katex"'), `Expected KaTeX output, got: ${blockHtml}`);
    assert.ok(
      blockHtml.includes("After"),
      `Expected trailing text 'After' not to be truncated, got: ${blockHtml}`,
    );

    const upstreamRepro = [
      "- $r(A)=n$ 时只有零解；$r(A)<n$ 时有无穷多解。",
      "",
      "**非齐次 $Ax=b$，$b\\ne0$**",
      "",
      "$$(A|b)=\\left(\\begin{array}{cc|c}\n2&7&6\\\\\n3&5&4\n\\end{array}\\right)$$",
      "",
      "最后一行说明。",
    ].join("\n");

    const upstreamHtml = renderToStaticMarkup(
      React.createElement(Markdown, {
        content: upstreamRepro,
        isAnimating: false,
      }),
    );

    assert.ok(
      upstreamHtml.includes("时有无穷多解"),
      `Expected text after $r(A)<n$ to be preserved, got: ${upstreamHtml}`,
    );
    assert.ok(
      upstreamHtml.includes("非齐次"),
      `Expected subsequent paragraphs to be preserved, got: ${upstreamHtml}`,
    );
    assert.ok(
      upstreamHtml.includes("最后一行说明"),
      `Expected final paragraph to be preserved, got: ${upstreamHtml}`,
    );
  });

  it("does not truncate LaTeX containing '<' while streaming (isAnimating=true)", () => {
    const cases = [
      { label: "inline $x<y$", content: "A $x<y$ B", expectedText: "B" },
      { label: "inline unclosed $x<y", content: "A $x<y", expectedText: "&lt;y" },
      { label: "inline \\(x<y\\)", content: "A \\(x<y\\) B", expectedText: "B" },
      { label: "block $$x<y$$", content: "Before\n\n$$x<y$$\n\nAfter", expectedText: "After" },
      {
        label: "multiline block $$",
        content: "Before\n\n$$\nx<y\n$$\n\nAfter",
        expectedText: "After",
      },
      { label: "block \\[x<y\\]", content: "Before\n\n\\[x<y\\]\n\nAfter", expectedText: "After" },
    ];

    for (const { label, content, expectedText } of cases) {
      const html = renderToStaticMarkup(
        React.createElement(Markdown, {
          content,
          isAnimating: true,
        }),
      );
      assert.ok(
        html.includes(expectedText),
        `[${label}] Expected '${expectedText}' to be preserved during streaming, got: ${html}`,
      );
    }
  });

  it("preserves non-triggering math variants, currency amounts, code blocks, and still strips incomplete HTML tags outside math while streaming", () => {
    const safeVariants = [
      "Spaced $x < y$ tail",
      "Less-or-equal $x<=y$ tail",
      "Digit $x<1$ tail",
      "Price is $10.",
      "Price is $10.\n\nNext $x<y$ tail",
      "Inline code `a<b` tail",
      "```ts\nconst ok = x<y;\n```\n\ntail",
    ];

    for (const content of safeVariants) {
      const html = renderToStaticMarkup(
        React.createElement(Markdown, {
          content,
          isAnimating: true,
        }),
      );
      const expected = content.includes("tail") ? "tail" : "$10";
      assert.ok(html.includes(expected), `Expected '${expected}' in rendered output, got: ${html}`);
    }

    const streamingHtmlTag = renderToStaticMarkup(
      React.createElement(Markdown, {
        content: "Hello <div",
        isAnimating: true,
      }),
    );
    assert.ok(streamingHtmlTag.includes("Hello"), `Expected 'Hello', got: ${streamingHtmlTag}`);
    assert.ok(
      !streamingHtmlTag.includes("&lt;div"),
      `Expected incomplete HTML tag outside math to be stripped while streaming, got: ${streamingHtmlTag}`,
    );

    const mathThenIncompleteTag = renderToStaticMarkup(
      React.createElement(Markdown, {
        content: "A $x<y$ B <span",
        isAnimating: true,
      }),
    );
    assert.ok(
      mathThenIncompleteTag.includes("B"),
      `Expected 'B' to be preserved before incomplete HTML tag, got: ${mathThenIncompleteTag}`,
    );
    assert.ok(
      !mathThenIncompleteTag.includes("&lt;span"),
      `Expected trailing incomplete HTML tag after math to be stripped, got: ${mathThenIncompleteTag}`,
    );
  });
});
