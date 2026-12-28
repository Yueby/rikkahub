import assert from "node:assert/strict";
import test from "node:test";

import {
  SVG_PREVIEW_CSP,
  buildCodePreviewSrcDoc,
  getCodePreviewSandbox,
} from "./code-preview-document";

test("getCodePreviewSandbox never grants same-origin, top-navigation, or popups", () => {
  const languages = ["html", "svg", "mermaid", "markdown", "unknown", null];

  for (const language of languages) {
    const tokens = getCodePreviewSandbox(language).split(/\s+/).filter(Boolean);
    assert.ok(
      !tokens.includes("allow-same-origin"),
      `allow-same-origin must not be present for ${String(language)}`,
    );
    assert.ok(
      !tokens.includes("allow-top-navigation"),
      `allow-top-navigation must not be present for ${String(language)}`,
    );
    assert.ok(
      !tokens.includes("allow-popups"),
      `allow-popups must not be present for ${String(language)}`,
    );
  }
});

test("getCodePreviewSandbox restricts SVG previews completely and isolates HTML/Mermaid to opaque origin", () => {
  assert.equal(getCodePreviewSandbox("svg"), "");
  assert.equal(getCodePreviewSandbox("html"), "allow-scripts");
  assert.equal(getCodePreviewSandbox("mermaid"), "allow-scripts");
  assert.equal(getCodePreviewSandbox(null), "");
});

test("buildCodePreviewSrcDoc wraps SVG with strict Content-Security-Policy", () => {
  const svg = '<svg xmlns="http://www.w3.org/2000/svg"><rect width="10" height="10" /></svg>';
  const doc = buildCodePreviewSrcDoc("svg", svg);

  assert.ok(
    doc.includes(`<meta http-equiv="Content-Security-Policy" content="${SVG_PREVIEW_CSP}" />`),
  );
  assert.ok(doc.includes(svg));
});

test("buildCodePreviewSrcDoc configures Mermaid with strict securityLevel", () => {
  const doc = buildCodePreviewSrcDoc("mermaid", "graph TD; A-->B;");

  assert.ok(doc.includes('securityLevel: "strict"'));
  assert.ok(!doc.includes('securityLevel: "loose"'));
});
