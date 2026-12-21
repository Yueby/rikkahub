package me.rerere.rikkahub.enhancement.cards

sealed interface MessagePiece {
    data class Markdown(val content: String) : MessagePiece
    data class HtmlCard(
        val html: String,
        val title: String,
        val collapsedByDefault: Boolean = false,
    ) : MessagePiece
}

object HtmlCardSplitter {
    private val marker = Regex("<|&lt;|`+|~{3,}", RegexOption.IGNORE_CASE)
    private val fence = Regex(" {0,3}(`{3,}|~{3,})[^\\r\\n]*")
    private val tag = Regex(
        """<!--[\s\S]*?-->|<!doctype\s+html[^>]*>|</?([a-z][\w:-]*)\b(?:[^>"']++|"[^"]*"|'[^']*')*+>""",
        RegexOption.IGNORE_CASE,
    )
    private val containers = setOf("div", "section", "article", "main", "aside", "header", "footer", "table", "svg")
    private val nestedUi = containers + setOf("p", "ul", "ol", "li", "img", "label", "progress", "meter", "h1", "h2", "h3", "h4")
    private val widgets = setOf("style", "script", "form", "button", "input", "select", "canvas", "iframe")
    private val rawText = setOf("style", "script", "textarea", "title")
    private val voidTags = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")
    private val cardAttributes = setOf("style", "class", "id")
    private val summary = Regex("""^\s*<summary\b[^>]*>([\s\S]*?)</summary\s*>""", RegexOption.IGNORE_CASE)
    private val htmlAttribute = Regex("""([^\s=/<>]+)(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?""")
    private val titles = listOf(
        Regex("""<!--\s*title\s*:\s*([\s\S]*?)-->""", RegexOption.IGNORE_CASE),
        Regex("""<title\b[^>]*>([\s\S]*?)</title\s*>""", RegexOption.IGNORE_CASE),
        Regex("""<h[1-4]\b[^>]*>([\s\S]*?)</h[1-4]\s*>""", RegexOption.IGNORE_CASE),
    )
    private val entity = Regex("""&(lt|gt|quot|apos|amp|nbsp|#39);""", RegexOption.IGNORE_CASE)
    private val escapedCardStart = Regex("""&lt;(?:!doctype\b|html\b|style\b)""", RegexOption.IGNORE_CASE)

    fun split(content: String, autoRenderFencedHtml: Boolean = false): List<MessagePiece> =
        split(content, autoRenderFencedHtml, allowDetails = true)

    private fun split(content: String, autoRender: Boolean, allowDetails: Boolean): List<MessagePiece> {
        if (!marker.containsMatchIn(content)) return listOf(MessagePiece.Markdown(content))
        val pieces = mutableListOf<MessagePiece>()
        var cursor = 0
        var markdownStart = 0
        var renderedFence = false
        val decoded by lazy(LazyThreadSafetyMode.NONE) { decodeWithOffsets(content) }
        val ends by lazy(LazyThreadSafetyMode.NONE) { indexElementEnds(content) }
        val decodedEnds by lazy(LazyThreadSafetyMode.NONE) { indexElementEnds(decoded.first) }
        fun emit(start: Int, end: Int, card: MessagePiece.HtmlCard) {
            if (start > markdownStart) pieces += MessagePiece.Markdown(content.substring(markdownStart, start))
            pieces += card
            markdownStart = end
        }

        while (cursor < content.length) {
            val next = marker.find(content, cursor) ?: break
            val start = next.range.first
            cursor = next.range.last + 1
            if (next.value.startsWith('`') || next.value.startsWith('~')) {
                val lineStart = content.lastIndexOf('\n', start - 1) + 1
                val opening = fence.matchAt(content, lineStart)
                if (opening != null && opening.groups[1]!!.range.first == start) {
                    val ticks = opening.groupValues[1]
                    val language = opening.value.trimStart().drop(ticks.length).trim().lowercase()
                    val closing = Regex("(?m)^ {0,3}" + ticks.first() + "{" + ticks.length + ",}[ \\t]*\\r?$")
                        .find(content, opening.range.last + 1)
                    cursor = closing?.let { it.range.last + 1 } ?: content.length
                    if (closing != null && (language in setOf("html-card", "rikka-card", "rikka-status") ||
                            autoRender && language in setOf("html", "htm"))
                    ) {
                        val html = content.substring(opening.range.last + 1, closing.range.first).trim()
                        if (html.isNotEmpty()) {
                            renderedFence = true
                            emit(lineStart, cursor, card(html))
                        }
                    }
                } else if (next.value.startsWith('`')) {
                    val closing = Regex("(?<!`)" + next.value + "(?!`)").find(content, cursor)
                    if (closing != null) cursor = closing.range.last + 1
                }
                continue
            }
            if (start > 0 && content[start - 1] == '\\') continue
            if (next.value.equals("&lt;", ignoreCase = true)) {
                if (escapedCardStart.matchAt(content, start) == null) continue
                val (decodedText, originalOffsets) = decoded
                val decodedStart = originalOffsets.binarySearch(start)
                if (decodedStart < 0) continue
                val parsed = rawCard(decodedText, decodedStart, autoRender, allowDetails, decodedEnds)
                if (parsed != null) {
                    cursor = originalOffsets[parsed.first]
                    emit(start, cursor, parsed.second)
                }
                continue
            }
            val parsed = rawCard(content, start, autoRender, allowDetails, ends)
            if (parsed != null) {
                cursor = parsed.first
                emit(start, cursor, parsed.second)
            } else {
                cursor = tag.matchAt(content, start)?.let { match ->
                    if (match.name() == "details" && !match.value.startsWith("</")) {
                        ends[start] ?: match.range.last + 1
                    } else {
                        match.range.last + 1
                    }
                } ?: cursor
            }
        }
        if (markdownStart < content.length) pieces += MessagePiece.Markdown(content.substring(markdownStart))
        // A details body can contain one fenced card or a group of raw HTML fragments.
        if (!allowDetails && renderedFence && pieces.count { it is MessagePiece.HtmlCard } != 1) {
            return listOf(MessagePiece.Markdown(content))
        }
        return pieces.ifEmpty { listOf(MessagePiece.Markdown(content)) }
    }

    private fun rawCard(
        content: String,
        start: Int,
        autoRender: Boolean,
        allowDetails: Boolean,
        ends: Map<Int, Int>,
    ): Pair<Int, MessagePiece.HtmlCard>? {
        val first = tag.matchAt(content, start) ?: return null
        if (first.value.startsWith("</")) return null
        val name = first.name()
        var end = when {
            first.value.startsWith("<!doctype", ignoreCase = true) -> {
                val firstElement = tag.find(content, first.range.last + 1) ?: return null
                if (firstElement.name() == "html") {
                    ends[firstElement.range.first] ?: return null
                } else {
                    val body = tag.findAll(content, firstElement.range.first).firstOrNull {
                        it.name() == "body" && !it.value.startsWith("</")
                    } ?: return null
                    ends[body.range.first] ?: return null
                }
            }
            first.value.startsWith("<!--") && titles.first().matches(first.value) -> {
                val next = tag.find(content, first.range.last + 1)?.takeUnless { it.value.startsWith("<!--") }
                    ?: return null
                if (content.substring(first.range.last + 1, next.range.first).isNotBlank()) return null
                val (nextEnd, nextCard) = rawCard(content, next.range.first, autoRender, allowDetails, ends) ?: return null
                return nextEnd to nextCard.copy(title = title(first.value) ?: nextCard.title)
            }
            name in containers || name in widgets || name == "html" || name == "details" ->
                ends[start] ?: return null
            else -> return null
        }
        if (name == "details") {
            if (!allowDetails || first.value.endsWith("/>")) return null
            val body = content.substring(first.range.last + 1, content.lastIndexOf("</", end - 1))
            val heading = summary.find(body)
            val pieces = split(body.drop(heading?.let { it.range.last + 1 } ?: 0), autoRender, allowDetails = false)
            val inner = pieces.filterIsInstance<MessagePiece.HtmlCard>()
            if (inner.isEmpty() || pieces.any { it is MessagePiece.Markdown && it.content.isNotBlank() }) {
                return null
            }
            return end to MessagePiece.HtmlCard(
                inner.joinToString("\n") { it.html },
                heading?.groupValues?.get(1)?.let(::readableTitle) ?: inner.first().title,
                collapsedByDefault = htmlAttribute.findAll(first.value, "<details".length)
                    .none { it.groupValues[1].equals("open", ignoreCase = true) },
            )
        }
        if (name == "style" || name == "script") {
            // Leading styles and scripts belong to the next container.
            while (true) {
                val next = tag.find(content, end) ?: break
                if (content.substring(end, next.range.first).isNotBlank() || next.value.startsWith("</")) break
                val nextName = next.name()
                if (nextName !in widgets && nextName !in containers) break
                end = ends[next.range.first] ?: break
                if (nextName != "style" && nextName != "script") break
            }
        }
        if (name in containers || name == "style" || name == "script") {
            while (true) {
                val next = adjacentTag(content, end) ?: break
                val nextEnd = ends[next.range.first] ?: break
                if (next.name() == "style") {
                    val following = adjacentTag(content, nextEnd)
                    if (following?.name() in containers) break
                } else if (next.name() != "script") {
                    break
                }
                end = nextEnd
            }
        }
        val html = content.substring(start, end)
        return if (shouldRenderAsHtmlCard(html)) end to card(html) else null
    }

    fun shouldRenderAsHtmlCard(html: String): Boolean {
        var uiCount = 0
        var hasContainer = false
        for (opening in tag.findAll(html).filterNot { it.value.startsWith("</") }) {
            val name = opening.name()
            if (name == "html" || name in widgets || opening.value.startsWith("<!doctype", true)) return true
            if (name in containers) {
                hasContainer = true
                if (htmlAttribute.findAll(opening.value, name.length + 1).any {
                        it.groupValues[1].lowercase() in cardAttributes && '=' in it.value
                    }
                ) return true
            }
            if (name in nestedUi) uiCount++
        }
        return hasContainer && uiCount >= 4
    }

    private fun adjacentTag(content: String, end: Int): MatchResult? {
        var start = end
        while (start < content.length && content[start].isWhitespace()) start++
        return tag.matchAt(content, start)?.takeUnless { it.value.startsWith("</") }
    }

    private fun indexElementEnds(content: String): Map<Int, Int> {
        val ends = mutableMapOf<Int, Int>()
        val openings = mutableMapOf<String, ArrayDeque<Int>>()
        var cursor = 0
        while (cursor < content.length) {
            val next = marker.find(content, cursor) ?: break
            val start = next.range.first
            cursor = next.range.last + 1
            if (next.value.startsWith('`') || next.value.startsWith('~')) {
                val lineStart = content.lastIndexOf('\n', start - 1) + 1
                val opening = fence.matchAt(content, lineStart)
                if (opening != null && opening.groups[1]!!.range.first == start) {
                    val ticks = opening.groupValues[1]
                    val closing = Regex("(?m)^ {0,3}" + ticks.first() + "{" + ticks.length + ",}[ \\t]*\\r?$")
                        .find(content, opening.range.last + 1)
                    cursor = closing?.let { it.range.last + 1 } ?: content.length
                } else if (next.value.startsWith('`')) {
                    val closing = Regex("(?<!`)" + next.value + "(?!`)").find(content, cursor)
                    if (closing != null) cursor = closing.range.last + 1
                }
                continue
            }
            if (start > 0 && content[start - 1] == '\\') continue
            if (next.value.equals("&lt;", ignoreCase = true)) continue
            val match = tag.matchAt(content, start) ?: continue
            cursor = match.range.last + 1
            val name = match.name()
            when {
                name.isEmpty() -> continue
                match.value.startsWith("</") -> openings[name]?.removeLastOrNull()?.let { ends[it] = cursor }
                name in voidTags || match.value.endsWith("/>") -> ends[start] = cursor
                name in rawText -> {
                    cursor = rawEnd(content, name, cursor) ?: break
                    ends[start] = cursor
                }
                else -> openings.getOrPut(name) { ArrayDeque() }.addLast(start)
            }
        }
        return ends
    }

    private fun rawEnd(content: String, name: String, start: Int): Int? =
        Regex("</$name\\s*>", RegexOption.IGNORE_CASE).find(content, start)?.range?.last?.plus(1)

    private fun MatchResult.name(): String = groupValues[1].lowercase()

    private fun card(html: String) = MessagePiece.HtmlCard(html, title(html) ?: "HTML 卡片")

    private fun title(html: String): String? =
        titles.firstNotNullOfOrNull { it.find(html)?.groupValues?.get(1)?.let(::readableTitle) }

    private fun readableTitle(html: String): String? = entity.replace(tag.replace(html, "")) {
        decodeEntity(it.value).toString()
    }.replace(Regex("""\s+"""), " ").trim().takeIf { it.isNotEmpty() }

    private fun decodeWithOffsets(content: String): Pair<String, IntArray> {
        val offsets = IntArray(content.length + 1)
        var source = 0
        val decoded = buildString {
            for (match in entity.findAll(content)) {
                while (source < match.range.first) {
                    offsets[length] = source
                    append(content[source++])
                }
                offsets[length] = source
                append(decodeEntity(match.value))
                source = match.range.last + 1
            }
            while (source < content.length) {
                offsets[length] = source
                append(content[source++])
            }
        }
        offsets[decoded.length] = content.length
        return decoded to offsets.copyOf(decoded.length + 1)
    }

    private fun decodeEntity(value: String): Char = when (value.lowercase()) {
        "&lt;" -> '<'
        "&gt;" -> '>'
        "&quot;" -> '"'
        "&apos;", "&#39;" -> '\''
        "&nbsp;" -> ' '
        else -> '&'
    }
}
