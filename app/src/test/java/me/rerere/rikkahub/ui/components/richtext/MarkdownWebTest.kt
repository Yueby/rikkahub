package me.rerere.rikkahub.ui.components.richtext

import androidx.compose.material3.darkColorScheme
import me.rerere.rikkahub.utils.base64Encode
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class MarkdownWebTest {
    private val assetsDir: File by lazy {
        listOf(
            File("src/main/assets"),
            File("app/src/main/assets"),
        ).firstOrNull { File(it, "html/mark.html").isFile }
            ?: error("Unable to locate app/src/main/assets from ${File("").absolutePath}")
    }

    private fun readAsset(relativePath: String): String =
        File(assetsDir, relativePath).readText()

    @Test
    fun `mark html enforces strict CSP and loads only bundled local assets`() {
        val html = readAsset("html/mark.html")

        assertTrue(
            "mark.html must declare a Content-Security-Policy meta tag",
            html.contains("""http-equiv="Content-Security-Policy""""),
        )
        assertTrue(
            "CSP must default-deny with default-src 'none'",
            html.contains("default-src 'none'"),
        )
        assertTrue(
            "CSP must restrict scripts to 'self'",
            html.contains("script-src 'self'"),
        )
        assertFalse(
            "mark.html must not import scripts from esm.sh",
            html.contains("esm.sh", ignoreCase = true),
        )
        assertFalse(
            "mark.html must not load assets from cdn.jsdelivr.net",
            html.contains("cdn.jsdelivr.net", ignoreCase = true),
        )

        val scriptTagRegex = Regex("""<script\b([^>]*)>([\s\S]*?)</script>""", RegexOption.IGNORE_CASE)
        val scripts = scriptTagRegex.findAll(html).toList()
        assertTrue("mark.html should load local preview scripts", scripts.isNotEmpty())
        scripts.forEach { match ->
            val attrs = match.groupValues[1]
            val body = match.groupValues[2].trim()
            assertTrue(
                "Every <script> tag in mark.html must load from https://rikkahub.local/assets/html/: $attrs",
                attrs.contains("""src="https://rikkahub.local/assets/html/"""),
            )
            assertTrue(
                "Inline script bodies are disallowed under script-src 'self'",
                body.isEmpty(),
            )
        }

        val localAssetRegex = Regex("""https://rikkahub\.local/assets/([^"'\s]+)""")
        val referencedAssets = localAssetRegex.findAll(html).map { it.groupValues[1] }.toList()
        assertTrue("mark.html should reference local assets", referencedAssets.isNotEmpty())
        referencedAssets.forEach { assetPath ->
            val file = File(assetsDir, assetPath)
            assertTrue("Referenced local asset must exist: $assetPath", file.isFile && file.length() > 0)
        }
    }

    @Test
    fun `mark preview script disables raw html loose mermaid and trusted katex`() {
        val script = readAsset("html/mark-preview.js")

        assertTrue("MarkdownIt must set html: false", script.contains("html: false"))
        assertFalse("MarkdownIt must not enable html: true", script.contains("html: true"))
        assertTrue(
            "Mermaid fence renderer must escape token content",
            script.contains("md.utils.escapeHtml(token.content.trim())"),
        )
        assertTrue(
            "Mermaid must initialize with securityLevel: 'strict'",
            script.contains("securityLevel: 'strict'"),
        )
        assertFalse(
            "Mermaid must not use securityLevel: 'loose'",
            script.contains("securityLevel: 'loose'"),
        )
        assertTrue(
            "Mermaid must disable htmlLabels",
            script.contains("htmlLabels: false"),
        )
        assertTrue("KaTeX must set trust: false", script.contains("trust: false"))
        assertFalse("KaTeX must never enable trust: true", script.contains("trust: true"))
        assertTrue(
            "Error rendering must assign textContent instead of innerHTML",
            script.contains("errorParagraph.textContent ="),
        )
    }

    @Test
    fun `renderMarkdownPreviewTemplate safely base64 encodes untrusted probes and replaces theme colors`() {
        val template = readAsset("html/mark.html")
        val untrustedMarkdown = """
            <div data-probe="webview-raw-html">probe</div>
            ```mermaid
            graph TD
              A["<img src=x onerror=alert(1)>"]
            ```
            ${'$'}\htmlData{probe=katex}{x}${'$'}
        """.trimIndent()

        val rendered = renderMarkdownPreviewTemplate(
            htmlTemplate = template,
            markdown = untrustedMarkdown,
            colorScheme = darkColorScheme(),
        )

        assertTrue(
            "Rendered HTML must embed the base64-encoded markdown in the meta tag",
            rendered.contains("""<meta name="markdown-base64" content="${untrustedMarkdown.base64Encode()}">"""),
        )
        assertFalse(
            "Rendered HTML must not contain raw unencoded probe markup",
            rendered.contains("""data-probe="webview-raw-html""""),
        )
        assertFalse(
            "All template placeholders must be replaced",
            Regex("""\{\{[A-Z0-9_]+\}\}""").containsMatchIn(rendered),
        )
    }
}
