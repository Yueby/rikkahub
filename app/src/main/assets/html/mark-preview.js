(() => {
    'use strict';

    const contentEl = document.getElementById('content');
    if (!contentEl) {
        return;
    }

    function renderError(error) {
        console.error('Error rendering markdown:', error);
        const errorParagraph = document.createElement('p');
        const message = error && error.message ? error.message : String(error);
        errorParagraph.textContent = 'Error rendering markdown content: ' + message;
        contentEl.replaceChildren(errorParagraph);
    }

    async function renderMarkdown() {
        try {
            const libs = window.RikkaMarkdownPreviewLibs;
            if (!libs) {
                throw new Error('Markdown preview libraries failed to load');
            }

            const {
                MarkdownIt,
                vscodeMarkdownItKatex,
                markdownItTaskLists,
                katex,
                hljs,
                Base64,
            } = libs;

            const md = new MarkdownIt({
                html: false,          // Disable raw HTML tags in untrusted markdown source
                xhtmlOut: false,      // Use '/' to close single tags (<br />)
                breaks: false,        // Convert '\n' in paragraphs into <br>
                langPrefix: 'language-',
                linkify: true,
                typographer: true,
                quotes: '“”‘’',
                highlight: function (str, lang) {
                    if (lang && hljs.getLanguage(lang)) {
                        try {
                            return '<pre class="hljs"><code>' +
                                hljs.highlight(str, { language: lang, ignoreIllegals: true }).value +
                                '</code></pre>';
                        } catch (__) {}
                    }
                    return '<pre class="hljs"><code>' + md.utils.escapeHtml(str) + '</code></pre>';
                }
            });

            // 传入已加载 mhchem 扩展的 katex 实例，并强制禁用 trust 以阻止 \htmlData 等命令注入原始 HTML
            md.use(vscodeMarkdownItKatex, {
                katex,
                trust: false,
                throwOnError: false,
                errorColor: '#cc0000'
            });

            md.use(markdownItTaskLists, {
                enabled: true,
                label: true,
                labelAfter: true
            });

            const defaultFenceRenderer = md.renderer.rules.fence || function (tokens, idx, options, env, renderer) {
                return renderer.renderToken(tokens, idx, options);
            };

            md.renderer.rules.fence = function (tokens, idx, options, env, renderer) {
                const token = tokens[idx];
                const info = token.info ? md.utils.unescapeAll(token.info).trim() : '';

                if (info === 'mermaid') {
                    const id = 'mermaid-' + Math.random().toString(36).slice(2, 11);
                    return `<div class="mermaid" id="${id}">${md.utils.escapeHtml(token.content.trim())}</div>\n`;
                }

                return defaultFenceRenderer(tokens, idx, options, env, renderer);
            };

            if (window.mermaid) {
                window.mermaid.initialize({
                    startOnLoad: false,
                    theme: window.matchMedia('(prefers-color-scheme: dark)').matches ? 'dark' : 'default',
                    securityLevel: 'strict',
                    htmlLabels: false,
                    flowchart: {
                        htmlLabels: false
                    },
                    fontFamily: 'inherit'
                });
            }

            const metaEl = document.querySelector('meta[name="markdown-base64"]');
            const markdownBase64 = metaEl ? (metaEl.getAttribute('content') || '') : '';
            let markdownContent = Base64.decode(markdownBase64);

            // Convert \[ ... \] to $$ ... $$ for LaTeX block math
            markdownContent = markdownContent.replace(/\\\[([\s\S]*?)\\\]/g, (match, content) => {
                return '\n$$\n' + content.trim() + '\n$$\n';
            });
            // Convert \( ... \) to $ ... $ for LaTeX inline math
            markdownContent = markdownContent.replace(/\\\(([\s\S]*?)\\\)/g, '$$$1$$');

            const html = md.render(markdownContent);
            contentEl.innerHTML = html;

            const mermaidElements = contentEl.querySelectorAll('.mermaid');
            if (mermaidElements.length > 0 && window.mermaid) {
                await window.mermaid.run({
                    nodes: mermaidElements
                });
            }

            contentEl.querySelectorAll('.math.inline').forEach(el => {
                try {
                    katex.render(el.textContent, el, {
                        throwOnError: false,
                        errorColor: '#cc0000',
                        trust: false
                    });
                } catch (e) {
                    console.warn('KaTeX inline render error:', e);
                }
            });

            contentEl.querySelectorAll('.math.block').forEach(el => {
                try {
                    katex.render(el.textContent, el, {
                        displayMode: true,
                        throwOnError: false,
                        errorColor: '#cc0000',
                        trust: false
                    });
                } catch (e) {
                    console.warn('KaTeX block render error:', e);
                }
            });

            contentEl.querySelectorAll('a[href^="http"]').forEach(link => {
                link.target = '_blank';
                link.rel = 'noopener noreferrer';
            });
        } catch (error) {
            renderError(error);
        }
    }

    renderMarkdown();
})();
