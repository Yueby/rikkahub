package me.rerere.rikkahub.enhancement.extensions

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import me.rerere.rikkahub.enhancement.cards.isAllowedCardImage
import me.rerere.rikkahub.enhancement.cards.publicCardImageUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.nio.ByteBuffer
import java.security.MessageDigest

data class ExtensionRenderResult(val text: String, val transformed: Boolean)

object ExtensionMessageRenderer {
    private const val MAX_ENTRIES = 200
    private val cache = LinkedHashMap<CacheKey, Pair<ExtensionRenderResult, Set<String>>>(16, 0.75f, true)
    private val revision = MutableStateFlow(0L)
    val revisionFlow: StateFlow<Long> = revision.asStateFlow()

    suspend fun render(
        context: Context,
        extensionIds: Set<String>,
        text: String,
        depth: Int,
        role: String,
        conversationId: String? = null,
        assistantId: String? = null,
        streaming: Boolean = false,
    ): ExtensionRenderResult = render(
        ExtensionRepository.forContext(context),
        extensionIds,
        text,
        depth,
        role,
        conversationId,
        assistantId,
        streaming,
    )

    internal suspend fun render(
        repository: ExtensionRepository,
        extensionIds: Set<String>,
        text: String,
        depth: Int,
        role: String,
        conversationId: String? = null,
        assistantId: String? = null,
        streaming: Boolean = false,
        previousImageUrls: Set<String> = emptySet(),
        extensionImageUrls: Map<String, Set<String>> = emptyMap(),
    ): ExtensionRenderResult = renderWithImageGrants(
        repository, extensionIds, text, depth, role, conversationId, assistantId, streaming,
        previousImageUrls, extensionImageUrls,
    ).first

    internal suspend fun renderWithImageGrants(
        repository: ExtensionRepository,
        extensionIds: Set<String>,
        text: String,
        depth: Int,
        role: String,
        conversationId: String? = null,
        assistantId: String? = null,
        streaming: Boolean = false,
        previousImageUrls: Set<String> = emptySet(),
        extensionImageUrls: Map<String, Set<String>> = emptyMap(),
    ): Pair<ExtensionRenderResult, Set<String>> = withContext(Dispatchers.Default) {
        val initialRevision = revision.value
        val extensions = repository.selected(extensionIds, ExtensionCapability.RENDER)
        if (extensions.isEmpty()) return@withContext ExtensionRenderResult(text, transformed = false) to emptySet()
        val runtime = repository.runtime
        if (streaming) {
            return@withContext applyExtensionsWithImageGrants(
                runtime,
                extensions,
                text,
                depth,
                role,
                conversationId,
                assistantId,
                streaming = true,
                previousImageUrls = previousImageUrls,
                extensionImageUrls = extensionImageUrls,
            )
        }
        val key = CacheKey(
            repository,
            extensions.map { it.manifest.id to it.contentDigest },
            depth,
            role,
            conversationId,
            assistantId,
            MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).toList(),
            imageUrlFingerprint(previousImageUrls),
            extensionImageUrlFingerprint(extensionImageUrls),
        )
        synchronized(cache) {
            if (initialRevision == revision.value) cache[key]?.let { return@withContext it }
        }
        val rendered = applyExtensionsWithImageGrants(
            runtime,
            extensions,
            text,
            depth,
            role,
            conversationId,
            assistantId,
            previousImageUrls = previousImageUrls,
            extensionImageUrls = extensionImageUrls,
        )
        synchronized(cache) {
            if (initialRevision == revision.value) {
                cache[key] = rendered
                if (cache.size > MAX_ENTRIES) cache.remove(cache.keys.first())
            }
        }
        rendered
    }

    internal suspend fun applyExtensions(
        runtime: ExtensionJsRuntime,
        extensions: List<InstalledExtension>,
        text: String,
        depth: Int,
        role: String,
        conversationId: String? = null,
        assistantId: String? = null,
        streaming: Boolean = false,
        previousImageUrls: Set<String> = emptySet(),
        extensionImageUrls: Map<String, Set<String>> = emptyMap(),
    ): ExtensionRenderResult = applyExtensionsWithImageGrants(
        runtime, extensions, text, depth, role, conversationId, assistantId, streaming,
        previousImageUrls, extensionImageUrls,
    ).first

    private suspend fun applyExtensionsWithImageGrants(
        runtime: ExtensionJsRuntime,
        extensions: List<InstalledExtension>,
        text: String,
        depth: Int,
        role: String,
        conversationId: String?,
        assistantId: String?,
        streaming: Boolean = false,
        previousImageUrls: Set<String>,
        extensionImageUrls: Map<String, Set<String>>,
    ): Pair<ExtensionRenderResult, Set<String>> {
        var transformed = false
        var output = text
        var granted = emptySet<String>()
        for (extension in extensions) {
            val stepInput = output
            val next = runtime.runRender(
                extension,
                stepInput,
                depth,
                role,
                conversationId = conversationId,
                assistantId = assistantId,
                streaming = streaming,
                suppressLogs = streaming,
            )
            if (next == stepInput) continue
            transformed = true
            val extensionGrants = extensionImageUrls[extension.manifest.id].orEmpty()
            val eligibleGrants = granted + extensionGrants
            // Keep the source as the baseline. Renderer-added text must never become a URL grant.
            output = stripNewRemoteImages(text, next, previousImageUrls + eligibleGrants)
            if (eligibleGrants.isNotEmpty()) {
                val afterImages = scannedHtmlImageUrls(output)
                val introduced = if (extensionGrants.isEmpty()) {
                    emptySet()
                } else {
                    (afterImages - scannedHtmlImageUrls(stepInput)).intersect(extensionGrants)
                }
                granted = granted.intersect(afterImages) + introduced
            }
        }
        return ExtensionRenderResult(output, transformed) to granted
    }

    fun invalidate() = synchronized(cache) {
        cache.clear()
        revision.value++
    }

    private val htmlImage = Regex("""<img(?=[\s/>])(?:[^'">]++|"[^"]*"|'[^']*')*+>""", RegexOption.IGNORE_CASE)
    private val rawMarkup = """<(?<raw>script|style)(?=[\s/>])(?:[^'">]++|"[^"]*"|'[^']*')*+>[\s\S]*?</\k<raw>\s*>"""
    private val htmlImageOrRawMarkup = Regex("""$rawMarkup|(?<image>${htmlImage.pattern})""", RegexOption.IGNORE_CASE)
    private val remoteUrl = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val markdownImage = Regex(
        """!\[(?:[^\[\]\\\r\n]*\]\(\s*(?:<([^<>\\\r\n]*)>|([^\s()<>\\]*))(?:[ \t]+(?:"[^"\\\r\n]*"|'[^'\\\r\n]*'))?\s*\))?"""
    )
    private val originalUrl = Regex(
        """(?<image>${htmlImage.pattern})|(?<markdown>${markdownImage.pattern})|${remoteUrl.pattern}""",
        RegexOption.IGNORE_CASE,
    )
    private val markdownImageOrMarkup = Regex(
        """(?<fence>^ {0,3}(?<marker>`{3,}|~{3,})(?<info>[^\r\n]*))|""" +
            """$rawMarkup|${htmlImage.pattern}|(?<markdown>${markdownImage.pattern})""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
    )

    private fun originalUrls(original: String, streaming: Boolean): Sequence<String> = sequence {
        for (match in originalUrl.findAll(original)) {
            // Parse image markup once. Its raw spelling may include entities or Markdown delimiters.
            when {
                match.groups["image"] != null -> yieldAll(htmlImageUrls(match.value))
                match.groups["markdown"] != null -> markdownImageUrl(
                    markdownImage.matchEntire(match.value)!!
                )?.let { yield(it) }
                // The final token may still be growing a path or signed query.
                !streaming || match.range.last != original.lastIndex -> yield(match.value)
            }
        }
    }

    internal fun originalCardImageUrls(original: String, streaming: Boolean = false): Set<String> {
        if (!original.contains("https:", ignoreCase = true) && '&' !in original) return emptySet()
        return originalUrls(original, streaming).mapNotNullTo(mutableSetOf(), ::publicCardImageUrl)
    }

    internal fun cardImageUrls(source: String, output: String, history: Set<String>, streaming: Boolean): Set<String> {
        val current = originalCardImageUrls(source, streaming)
        if (history.isEmpty() || source == output) return current
        // Unrelated previous links must not disable the private bridge for a local-only card.
        return current + originalCardImageUrls(output, streaming).intersect(history)
    }

    private fun stripNewRemoteImages(original: String, output: String, previousImageUrls: Set<String>): String {
        val allowed = originalUrls(original, streaming = false).mapNotNullTo(mutableSetOf()) { it.toHttpUrlOrNull() }
        fun isNewRemote(url: String, html: Boolean = false): Boolean {
            val parsed = url.toHttpUrlOrNull()
            return if (parsed != null) {
                parsed !in allowed && !(html && isAllowedCardImage(url, previousImageUrls))
            } else {
                url.trimStart().startsWith("http:", ignoreCase = true) ||
                    url.trimStart().startsWith("https:", ignoreCase = true)
            }
        }

        var fence: String? = null
        val sanitizedMarkdown = markdownImageOrMarkup.replace(output) { match ->
            val openFence = fence
            val marker = match.groups["marker"]?.value
            when {
                marker != null -> {
                    if (openFence == null) {
                        fence = marker
                    } else if (marker.startsWith(openFence) && match.groups["info"]!!.value.isBlank()) {
                        fence = null
                    }
                    match.value
                }
                openFence == null && match.groups["markdown"] != null -> {
                    val url = markdownImageUrl(markdownImage.matchEntire(match.value)!!)
                    // Reference images have destinations defined elsewhere.
                    when {
                        url == null -> "&#33;["
                        isNewRemote(url) -> " "
                        else -> match.value
                    }
                }
                else -> match.value
            }
        }
        // Sanitize HTML independently of Markdown fences and image syntax.
        return htmlImageOrRawMarkup.replace(sanitizedMarkdown) { match ->
            if (match.groups["image"] != null && htmlImageUrls(match.value).any { isNewRemote(it, html = true) }) {
                " "
            } else {
                match.value
            }
        }
    }

    private fun markdownImageUrl(match: MatchResult): String? {
        val destination = match.groups[1]?.value ?: match.groups[2]?.value ?: return null
        return Parser.unescapeEntities(destination, false)
    }

    private fun htmlImageUrls(tag: String): Sequence<String> {
        val image = Jsoup.parseBodyFragment(tag).selectFirst("img") ?: return emptySequence()
        return sequenceOf(image.attr("src")) + image.attr("srcset").splitToSequence(',')
            .map { it.trim().takeWhile { char -> !char.isWhitespace() } }
    }

    private fun scannedHtmlImageUrls(text: String): Set<String> = htmlImageOrRawMarkup.findAll(text)
        .filter { it.groups["image"] != null }
        .flatMap { htmlImageUrls(it.value) }
        .mapNotNullTo(mutableSetOf(), ::publicCardImageUrl)

    private fun imageUrlFingerprint(urls: Set<String>): List<Byte> = fingerprint { addUrls(urls) }

    private fun extensionImageUrlFingerprint(grants: Map<String, Set<String>>): List<Byte> = fingerprint {
        addSize(grants.size)
        for ((extensionId, urls) in grants.toSortedMap()) {
            addString(extensionId)
            addUrls(urls)
        }
    }

    private inline fun fingerprint(write: ImageGrantDigest.() -> Unit): List<Byte> =
        ImageGrantDigest().apply(write).finish()

    private class ImageGrantDigest {
        private val digest = MessageDigest.getInstance("SHA-256")
        private val sizeBytes = ByteBuffer.allocate(Int.SIZE_BYTES)

        fun addSize(size: Int) = digest.update(sizeBytes.putInt(0, size).array())

        fun addString(value: String) {
            val bytes = value.encodeToByteArray()
            addSize(bytes.size)
            digest.update(bytes)
        }

        fun addUrls(urls: Set<String>) {
            addSize(urls.size)
            urls.sorted().forEach(::addString)
        }

        fun finish(): List<Byte> = digest.digest().toList()
    }

    private data class CacheKey(
        val repository: ExtensionRepository,
        val extensions: List<Pair<String, String>>,
        val depth: Int,
        val role: String,
        val conversationId: String?,
        val assistantId: String?,
        val textHash: List<Byte>,
        val previousImageUrlsHash: List<Byte>,
        val extensionImageUrlsHash: List<Byte>,
    )
}
