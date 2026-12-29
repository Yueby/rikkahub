export const SVG_PREVIEW_CSP = "default-src 'none'; img-src data: blob:; style-src 'unsafe-inline'";

export function getCodePreviewSandbox(normalizedLanguage: string | null): string {
  if (normalizedLanguage === "html" || normalizedLanguage === "mermaid") {
    return "allow-scripts";
  }

  return "";
}

export function buildCodePreviewSrcDoc(normalizedLanguage: string | null, code: string): string {
  if (normalizedLanguage === "html") {
    return code;
  }

  if (normalizedLanguage === "svg") {
    return `<!doctype html><html><head><meta charset="UTF-8" /><meta http-equiv="Content-Security-Policy" content="${SVG_PREVIEW_CSP}" /></head><body style="margin:0;display:flex;align-items:center;justify-content:center;padding:16px;">${code}</body></html>`;
  }

  if (normalizedLanguage === "mermaid") {
    const encodedCode = encodeURIComponent(code);
    return `<!doctype html>
<html>
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0" />
    <style>
      html, body {
        margin: 0;
        padding: 0;
        background: #ffffff;
        color: #1f2937;
        font-family: ui-sans-serif, system-ui, sans-serif;
      }
      #container {
        min-height: 100vh;
        box-sizing: border-box;
        padding: 16px;
        display: flex;
        flex-direction: column;
        align-items: center;
      }
      #diagram {
        width: 100%;
      }
      #error {
        width: 100%;
        white-space: pre-wrap;
        color: #b91c1c;
        background: #fef2f2;
        border: 1px solid #fecaca;
        border-radius: 8px;
        padding: 12px;
        font-size: 12px;
      }
      #error:empty {
        position: absolute;
        width: 1px;
        height: 1px;
        padding: 0;
        margin: -1px;
        overflow: hidden;
        clip: rect(0, 0, 0, 0);
        white-space: nowrap;
        border: 0;
      }
    </style>
  </head>
  <body>
    <div id="container">
      <div id="diagram"></div>
      <pre id="error" role="alert" aria-live="assertive" aria-atomic="true"></pre>
    </div>
    <script type="module">
      import mermaid from "https://esm.sh/mermaid@11";

      const source = decodeURIComponent("${encodedCode}");
      const diagram = document.getElementById("diagram");
      const errorEl = document.getElementById("error");

      mermaid.initialize({
        startOnLoad: false,
        securityLevel: "strict",
      });

      try {
        const id = "mermaid-" + Math.random().toString(36).slice(2);
        const result = await mermaid.render(id, source.trim());
        if (diagram) {
          diagram.innerHTML = result.svg;
        }
      } catch (error) {
        if (errorEl) {
          errorEl.textContent = error instanceof Error ? error.message : String(error);
        }
      }
    </script>
  </body>
</html>`;
  }

  return "";
}
