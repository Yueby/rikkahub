package me.rerere.rikkahub.enhancement.extensions

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.jsoup.Jsoup
import org.jsoup.parser.Parser
import java.security.MessageDigest

data class ExtensionRenderResult(val text: String, val transformed: Boolean)

object ExtensionMessageRenderer {
    private const val MAX_ENTRIES = 200
    private val cache = LinkedHashMap<CacheKey, ExtensionRenderResult>(16, 0.75f, true)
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
    ): ExtensionRenderResult = withContext(Dispatchers.Default) {
        val initialRevision = revision.value
        val extensions = repository.selected(extensionIds, ExtensionCapability.RENDER)
        if (extensions.isEmpty()) return@withContext ExtensionRenderResult(text, transformed = false)
        val runtime = repository.runtime
        if (streaming) {
            return@withContext applyExtensions(
                runtime,
                extensions,
                text,
                depth,
                role,
                conversationId,
                assistantId,
                streaming = true
            )
        }
        val key = CacheKey(
            repository,
            extensions.map { it.manifest.id to it.manifest.version },
            depth,
            role,
            conversationId,
            assistantId,
            MessageDigest.getInstance("SHA-256").digest(text.encodeToByteArray()).toList(),
        )
        synchronized(cache) {
            if (initialRevision == revision.value) cache[key]?.let { return@withContext it }
        }
        val rendered = applyExtensions(runtime, extensions, text, depth, role, conversationId, assistantId)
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
    ): ExtensionRenderResult {
        var transformed = false
        var output = text
        for (extension in extensions) {
            val next = runtime.runRender(
                extension,
                output,
                depth,
                role,
                conversationId = conversationId,
                assistantId = assistantId,
                streaming = streaming,
                suppressLogs = streaming,
            )
            transformed = transformed || next != output
            output = next
        }
        if (transformed) output = stripNewRemoteImages(text, output)
        return ExtensionRenderResult(output, transformed)
    }

    fun invalidate() = synchronized(cache) {
        cache.clear()
        revision.value++
    }

    private val htmlImage = Regex("""<img(?=[\s/>])(?:[^'">]++|"[^"]*"|'[^']*')*+>""", RegexOption.IGNORE_CASE)
    private val remoteUrl = Regex("""https?://[^\s<>"']+""", RegexOption.IGNORE_CASE)
    private val markdownImage = Regex(
        """!\[(?:[^\[\]\\\r\n]*\]\(\s*(?:<([^<>\\\r\n]*)>|([^\s()<>\\]*))(?:[ \t]+(?:"[^"\\\r\n]*"|'[^'\\\r\n]*'))?\s*\))?"""
    )
    private val imageOrMarkup = Regex(
        """(?<fence>^ {0,3}(?<marker>`{3,}|~{3,})(?<info>[^\r\n]*))|""" +
            """<(?<raw>script|style)(?=[\s/>])(?:[^'">]++|"[^"]*"|'[^']*')*+>[\s\S]*?</\k<raw>\s*>|""" +
            """(?<image>${htmlImage.pattern})|(?<markdown>${markdownImage.pattern})""",
        setOf(RegexOption.IGNORE_CASE, RegexOption.MULTILINE),
    )

    private fun stripNewRemoteImages(original: String, output: String): String {
        val allowed = buildSet {
            remoteUrl.findAll(original).mapNotNullTo(this) { it.value.toHttpUrlOrNull() }
            markdownImage.findAll(original)
                .mapNotNullTo(this) { markdownImageUrl(it)?.toHttpUrlOrNull() }
            htmlImage.findAll(original).flatMap { htmlImageUrls(it.value) }
                .mapNotNullTo(this) { it.toHttpUrlOrNull() }
        }
        fun isNewRemote(url: String): Boolean {
            val parsed = url.toHttpUrlOrNull()
            return if (parsed != null) {
                parsed !in allowed
            } else {
                url.trimStart().startsWith("http:", ignoreCase = true) ||
                    url.trimStart().startsWith("https:", ignoreCase = true)
            }
        }

        var fence: String? = null
        return imageOrMarkup.replace(output) { match ->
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
                match.groups["image"] != null && htmlImageUrls(match.value).any(::isNewRemote) -> " "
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
    private data class CacheKey(
        val repository: ExtensionRepository,
        val extensions: List<Pair<String, String>>,
        val depth: Int,
        val role: String,
        val conversationId: String?,
        val assistantId: String?,
        val textHash: List<Byte>,
    )
}
