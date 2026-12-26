package me.rerere.rikkahub.enhancement.cards

sealed interface MessagePiece {
    data class Markdown(val content: String) : MessagePiece
    data class HtmlCard(
        val html: String,
        val title: String,
        val collapsedByDefault: Boolean = false,
        val sourceLanguage: String = "html",
    ) : MessagePiece
}

object HtmlCardSplitter {
    private val marker = Regex("<|&lt;|`+|~{3,}", RegexOption.IGNORE_CASE)
    private val fence = Regex("""(`{3,}|~{3,})(.*)""")
    private val blockPrefix = Regex("""(?:>|(?:[-+*]|[0-9]{1,9}[.)])(?=[ \t]))[ \t]?""")
    private val tag = Regex(
        """<!--[\s\S]*?-->|<!doctype\s+html[^<>]*>|</?([a-z][\w:-]*)\b(?:[^>"']++|"[^"]*"|'[^']*')*+>""",
        RegexOption.IGNORE_CASE,
    )
    private val containers = setOf("div", "section", "article", "main", "aside", "header", "footer", "table", "svg")
    private val nestedUi = containers + setOf("p", "ul", "ol", "li", "img", "label", "progress", "meter", "h1", "h2", "h3", "h4")
    private val widgets = setOf("style", "script", "form", "button", "input", "select", "canvas", "iframe")
    private val rawText = setOf("style", "script", "textarea", "title")
    private val voidTags = setOf("area", "base", "br", "col", "embed", "hr", "img", "input", "link", "meta", "param", "source", "track", "wbr")
    private val cardAttributes = setOf("style", "class", "id")
    private val svgOpening = Regex("""<svg(?=\s|>|/)""", RegexOption.IGNORE_CASE)
    private val svgClosing = Regex("""</svg\s*>""", RegexOption.IGNORE_CASE)
    private val svgGraphics = setOf(
        "path", "rect", "circle", "ellipse", "line", "polyline", "polygon", "text", "g", "use", "image", "foreignobject",
    )
    private val summary = Regex("""^\s*<summary\b[^>]*>([\s\S]*?)</summary\s*>""", RegexOption.IGNORE_CASE)
    private val htmlAttribute = Regex("""([^\s=/<>]+)(?:\s*=\s*(?:"[^"]*"|'[^']*'|[^\s>]+))?""")
    private val titles = listOf(
        Regex("""<!--\s*title\s*:\s*([\s\S]*?)-->""", RegexOption.IGNORE_CASE),
        Regex("""<title\b[^>]*>([\s\S]*?)</title\s*>""", RegexOption.IGNORE_CASE),
        Regex("""<h[1-4]\b[^>]*>([\s\S]*?)</h[1-4]\s*>""", RegexOption.IGNORE_CASE),
    )
    private val entity = Regex("""&(lt|gt|quot|apos|amp|nbsp|#39);""", RegexOption.IGNORE_CASE)
    private val escapedCardStart = Regex("""&lt;(?:!doctype\b|html\b|style\b)""", RegexOption.IGNORE_CASE)
    private val trailingRawTags = listOf("<script", "<style")

    fun split(
        content: String,
        autoRenderFencedHtml: Boolean = false,
        streaming: Boolean = false,
    ): List<MessagePiece> = split(content, autoRenderFencedHtml, allowDetails = true, streaming = streaming)

    private fun split(content: String, autoRender: Boolean, allowDetails: Boolean, streaming: Boolean): List<MessagePiece> {
        if (!marker.containsMatchIn(content)) return listOf(MessagePiece.Markdown(content))
        val pieces = mutableListOf<MessagePiece>()
        var cursor = 0
        var markdownStart = 0
        var renderedFence = false
        val decoded by lazy(LazyThreadSafetyMode.NONE) { decodeWithOffsets(content) }
        val code = protectedCodeRanges(content)
        val codeCursor = CodeRangeCursor(code)
        val index by lazy(LazyThreadSafetyMode.NONE) { indexElementEnds(content, code, streaming) }
        val decodedIndex by lazy(LazyThreadSafetyMode.NONE) {
            indexElementEnds(decoded.first, protectedCodeRanges(decoded.first), streaming)
        }
        fun emit(start: Int, end: Int, card: MessagePiece.HtmlCard) {
            if (start > markdownStart) pieces += MessagePiece.Markdown(content.substring(markdownStart, start))
            pieces += card
            markdownStart = end
        }

        while (cursor < content.length) {
            val next = marker.find(content, cursor) ?: break
            val start = next.range.first
            cursor = next.range.last + 1
            val protected = codeCursor.at(start)
            if (protected != null) {
                cursor = protected.end
                val svgFence = protected.language == "svg" || protected.language == "svg-card"
                if (svgFence || protected.language in setOf("html-card", "rikka-card", "rikka-status") ||
                    autoRender && protected.language in setOf("html", "htm")
                ) {
                    val html = content.substring(protected.bodyStart, protected.bodyEnd).trim()
                    if (html.isNotEmpty() && (!svgFence || containsSvgElement(html))) {
                        renderedFence = true
                        emit(protected.start, cursor, card(html, isSvg = svgFence))
                    }
                }
                continue
            }
            if (next.value.startsWith('`') || next.value.startsWith('~')) {
                cursor = skipInlineCode(content, next, streaming)
                continue
            }
            if (start > 0 && content[start - 1] == '\\') continue
            if (next.value.equals("&lt;", ignoreCase = true)) {
                if (escapedCardStart.matchAt(content, start) == null) continue
                val (decodedText, originalOffsets) = decoded
                val decodedStart = originalOffsets.binarySearch(start)
                if (decodedStart < 0) continue
                val parsed = rawCard(decodedText, decodedStart, autoRender, allowDetails, decodedIndex, streaming)
                if (parsed != null) {
                    cursor = originalOffsets[parsed.first]
                    parsed.second?.let { emit(start, cursor, it) }
                }
                continue
            }
            val parsed = rawCard(content, start, autoRender, allowDetails, index, streaming)
            if (parsed != null) {
                cursor = parsed.first
                parsed.second?.let { emit(start, cursor, it) }
            } else {
                val match = tag.matchAt(content, start) ?: continue
                cursor = match.range.last + 1
                val isOpening = !match.value.startsWith("</") && !match.value.endsWith("/>")
                if (isOpening) {
                    val matchName = match.name()
                    val end = index.ends[start]
                    when {
                        matchName == "details" -> {
                            if (end != null) cursor = end
                            else if (streaming) break
                        }
                        streaming && (
                            match.value.startsWith("<!doctype", ignoreCase = true) &&
                                index.documentElements[start]?.let(index.ends::get) == null ||
                                (matchName in containers || matchName == "html" || matchName == "form") && end == null
                            ) -> break
                    }
                }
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
        index: ElementIndex,
        streaming: Boolean,
    ): Pair<Int, MessagePiece.HtmlCard?>? {
        val first = tag.matchAt(content, start) ?: return null
        if (first.value.startsWith("</")) return null
        val ends = index.ends
        val name = first.name()
        var end = when {
            first.value.startsWith("<!doctype", ignoreCase = true) -> {
                val element = index.documentElements[start] ?: return null
                ends[element] ?: return null
            }
            first.value.startsWith("<!--") && titles.first().matches(first.value) -> {
                val next = tag.find(content, first.range.last + 1)?.takeUnless { it.value.startsWith("<!--") }
                    ?: return null
                if (content.substring(first.range.last + 1, next.range.first).isNotBlank()) return null
                val (nextEnd, nextCard) = rawCard(content, next.range.first, autoRender, allowDetails, index, streaming)
                    ?: return null
                return nextEnd to nextCard?.let { it.copy(title = title(first.value) ?: it.title) }
            }
            name in containers || name in widgets || name == "html" || name == "details" ->
                ends[start] ?: return null
            else -> return null
        }
        if (name == "details") {
            if (!allowDetails || first.value.endsWith("/>")) return null
            val body = content.substring(first.range.last + 1, content.lastIndexOf("</", end - 1))
            val heading = summary.find(body)
            val pieces = split(
                body.drop(heading?.let { it.range.last + 1 } ?: 0), autoRender, allowDetails = false, streaming = false,
            )
            val inner = pieces.filterIsInstance<MessagePiece.HtmlCard>()
            if (inner.isEmpty() || pieces.any { it is MessagePiece.Markdown && it.content.isNotBlank() }) {
                return null
            }
            return end to MessagePiece.HtmlCard(
                inner.joinToString("\n") { it.html },
                heading?.groupValues?.get(1)?.let(::readableTitle) ?: inner.first().title,
                collapsedByDefault = htmlAttribute.findAll(first.value, "<details".length)
                    .none { it.groupValues[1].equals("open", ignoreCase = true) },
                sourceLanguage = if (inner.size == 1 && inner.first().sourceLanguage == "svg") "svg" else "html",
            )
        }
        if (name == "style" || name == "script") {
            // Leading styles and scripts belong to the next container.
            var absorbedBody = false
            var trailingBoundary = true
            while (true) {
                val next = tag.find(content, end)
                if (next == null) {
                    val tail = content.substring(end).trimStart()
                    if (tail.isNotEmpty() && !tail.startsWith("<")) trailingBoundary = false
                    break
                }
                if (content.substring(end, next.range.first).isNotBlank() || next.value.startsWith("</")) {
                    trailingBoundary = false
                    break
                }
                val nextName = next.name()
                if (nextName !in widgets && nextName !in containers) {
                    trailingBoundary = false
                    break
                }
                val nextEnd = ends[next.range.first]
                if (nextEnd == null) {
                    if (streaming) return content.length to null
                    break
                }
                end = nextEnd
                if (nextName != "style" && nextName != "script") {
                    absorbedBody = true
                    break
                }
            }
            if (streaming && !absorbedBody) {
                return if (trailingBoundary) content.length to null else end to null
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
            if (streaming && awaitingTrailingRawTag(content, end, ends)) {
                // Advance past the held fragment so nested widgets cannot render on their own.
                return end to null
            }
        }
        val followingExample = index.exampleStarts.binarySearch(start).let { if (it < 0) -it - 1 else it }
        if (index.exampleStarts.getOrNull(followingExample)?.let { it < end } == true) return null
        val html = content.substring(start, end)
        if (!shouldRenderAsHtmlCard(html)) return null
        val isStandaloneSvg = svgOpening.matchAt(first.value, 0) != null && end == ends[start]
        return end to card(html, isSvg = isStandaloneSvg)
    }

    fun shouldRenderAsHtmlCard(html: String): Boolean {
        var uiCount = 0
        var hasContainer = false
        var svgDepth = 0
        for (opening in tag.findAll(html)) {
            val name = opening.name()
            if (opening.value.startsWith("</")) {
                if (svgDepth > 0 && svgClosing.matches(opening.value)) svgDepth--
                continue
            }
            val isSvg = name == "svg" && svgOpening.matchAt(opening.value, 0) != null
            if (isSvg && !opening.value.endsWith("/>")) svgDepth++
            if (svgDepth > 0 && name in svgGraphics) return true
            if (name == "html" || name in widgets || opening.value.startsWith("<!doctype", true)) return true
            if (name in containers) {
                hasContainer = true
                if (htmlAttribute.findAll(opening.value, name.length + 1).any {
                        val attribute = it.groupValues[1].lowercase()
                        '=' in it.value && (attribute in cardAttributes || isSvg && attribute == "viewbox")
                    }
                ) return true
            }
            if (name in nestedUi) uiCount++
        }
        return hasContainer && uiCount >= 4
    }

    private fun containsSvgElement(html: String): Boolean {
        var depth = 0
        var hasCompleteSvg = false
        var cursor = 0
        for (match in tag.findAll(html)) {
            if (match.range.first < cursor) continue
            val markup = match.value
            val name = match.name()
            if (name == "svg" && svgOpening.matchAt(markup, 0) != null) {
                if (markup.endsWith("/>")) {
                    if (depth == 0) hasCompleteSvg = true
                } else {
                    depth++
                }
            } else if (svgClosing.matches(markup)) {
                if (depth == 0) return false
                depth--
                if (depth == 0) hasCompleteSvg = true
            } else if (name in rawText && !markup.startsWith("</") && !markup.endsWith("/>")) {
                cursor = rawEnd(html, name, match.range.last + 1) ?: return false
            }
        }
        return hasCompleteSvg && depth == 0
    }

    private fun awaitingTrailingRawTag(content: String, end: Int, ends: Map<Int, Int>): Boolean {
        val start = firstNonWhitespaceIndex(content, end)
        val length = content.length - start
        if (length == 0) return true
        return trailingRawTags.any { name ->
            content.regionMatches(start, name, 0, minOf(length, name.length), ignoreCase = true) &&
                (length <= name.length || content[start + name.length].let { it.isWhitespace() || it == '>' || it == '/' }) &&
                start !in ends
        }
    }

    private fun firstNonWhitespaceIndex(content: String, end: Int): Int {
        var start = end
        while (start < content.length && content[start].isWhitespace()) start++
        return start
    }

    private fun adjacentTag(content: String, end: Int): MatchResult? =
        tag.matchAt(content, firstNonWhitespaceIndex(content, end))?.takeUnless { it.value.startsWith("</") }

    private data class ElementIndex(
        val ends: Map<Int, Int>,
        val documentElements: Map<Int, Int>,
        val exampleStarts: List<Int>,
    )

    private fun indexElementEnds(content: String, code: List<CodeRange>, streaming: Boolean): ElementIndex {
        val ends = mutableMapOf<Int, Int>()
        val openings = mutableMapOf<String, ArrayDeque<Int>>()
        val documentElements = mutableMapOf<Int, Int>()
        val awaitingBody = mutableListOf<Int>()
        var precedingDoctype: Int? = null
        val codeCursor = CodeRangeCursor(code)
        var cursor = 0
        while (cursor < content.length) {
            val next = marker.find(content, cursor) ?: break
            val start = next.range.first
            cursor = next.range.last + 1
            val protected = codeCursor.at(start)
            if (protected != null) {
                cursor = protected.end
                continue
            }
            if (next.value.startsWith('`') || next.value.startsWith('~')) {
                cursor = skipInlineCode(content, next, streaming)
                continue
            }
            if (start > 0 && content[start - 1] == '\\') continue
            if (next.value.equals("&lt;", ignoreCase = true)) continue
            val match = tag.matchAt(content, start) ?: continue
            cursor = match.range.last + 1
            val name = match.name()
            val closing = match.value.startsWith("</")
            precedingDoctype?.let {
                if (name == "html" && !closing) documentElements[it] = start else awaitingBody += it
            }
            precedingDoctype = start.takeIf { match.value.startsWith("<!doctype", ignoreCase = true) }
            if (name == "body" && !closing) {
                for (doctype in awaitingBody) documentElements[doctype] = start
                awaitingBody.clear()
            }
            when {
                name.isEmpty() -> continue
                closing -> openings[name]?.removeLastOrNull()?.let { ends[it] = cursor }
                name in voidTags || match.value.endsWith("/>") -> ends[start] = cursor
                name in rawText -> {
                    cursor = rawEnd(content, name, cursor) ?: break
                    ends[start] = cursor
                }
                else -> openings.getOrPut(name) { ArrayDeque() }.addLast(start)
            }
        }
        return ElementIndex(ends, documentElements, code.filter { it.blocksRawCard }.map { it.start })
    }

    private data class CodeRange(
        val start: Int,
        val end: Int,
        val blocksRawCard: Boolean = false,
        val language: String? = null,
        val bodyStart: Int = 0,
        val bodyEnd: Int = 0,
    )

    private class CodeRangeCursor(private val ranges: List<CodeRange>) {
        private var index = 0

        fun at(offset: Int): CodeRange? {
            while (index < ranges.size && ranges[index].end <= offset) index++
            return ranges.getOrNull(index)?.takeIf { it.start <= offset }
        }
    }

    private data class OpenFence(
        val start: Int,
        val bodyStart: Int,
        val ticks: String,
        val language: String?,
        val quoteDepth: Int,
        val listIndent: Int,
    )

    private fun protectedCodeRanges(content: String): List<CodeRange> {
        val result = mutableListOf<CodeRange>()
        var opening: OpenFence? = null
        var activeListIndent = 0
        var previousQuoteDepth = 0
        var afterBlank = true
        var start = 0
        while (start < content.length) {
            val lineEnd = content.indexOf('\n', start).let { if (it < 0) content.length else it }
            val nextLine = minOf(lineEnd + 1, content.length)
            val line = content.substring(start, lineEnd).trimEnd('\r')
            var offset = 0
            var quoteDepth = 0
            var listPrefixEnd = 0
            var quotePrefixEnd = 0
            while (true) {
                val indentStart = offset
                while (offset < line.length && (line[offset] == ' ' || line[offset] == '\t')) offset++
                val indentationBase = if (indentStart == quotePrefixEnd && quoteDepth == previousQuoteDepth &&
                    offset - indentStart >= activeListIndent
                ) {
                    indentStart + activeListIndent
                } else {
                    indentStart
                }
                if (offset - indentationBase >= 4 || '\t' in line.substring(indentationBase, offset)) break
                val prefix = blockPrefix.matchAt(line, offset) ?: break
                offset = prefix.range.last + 1
                if (prefix.value.startsWith('>')) {
                    quoteDepth++
                    quotePrefixEnd = offset
                } else {
                    listPrefixEnd = offset
                }
            }
            val indent = offset - quotePrefixEnd
            val blank = offset == line.length
            val ticks = fence.matchAt(line, offset)
            val open = opening
            if (open != null) {
                if (quoteDepth < open.quoteDepth || !blank && indent < open.listIndent) {
                    result += CodeRange(open.start, start, blocksRawCard = true)
                    opening = null
                } else {
                    if (ticks != null) {
                        val marker = ticks.groupValues[1]
                        if (marker.first() == open.ticks.first() && marker.length >= open.ticks.length &&
                            ticks.groupValues[2].isBlank()
                        ) {
                            result += CodeRange(open.start, lineEnd, true, open.language, open.bodyStart, start)
                            opening = null
                        }
                    }
                    afterBlank = blank
                    start = nextLine
                    continue
                }
            }
            if (previousQuoteDepth != quoteDepth || !blank && indent < activeListIndent) activeListIndent = 0
            if (listPrefixEnd > quotePrefixEnd) activeListIndent = listPrefixEnd - quotePrefixEnd
            previousQuoteDepth = quoteDepth
            val codeIndent = indent - activeListIndent
            val indented = codeIndent >= 4 || '\t' in line.substring((quotePrefixEnd + activeListIndent).coerceAtMost(offset), offset)
            if (!blank && indented) {
                // An indented block after a blank line can stand on its own as a Markdown code example.
                result += CodeRange(start, nextLine, blocksRawCard = afterBlank || quoteDepth > 0)
            } else if (ticks != null) {
                val marker = ticks.groupValues[1]
                val info = ticks.groupValues[2].trim()
                if (marker.first() != '`' || '`' !in info) {
                    val language = info.lowercase().takeIf { quoteDepth == 0 && activeListIndent == 0 }
                    opening = OpenFence(start, nextLine, marker, language, quoteDepth, activeListIndent)
                }
            }
            afterBlank = blank
            start = nextLine
        }
        opening?.let { result += CodeRange(it.start, content.length, blocksRawCard = true) }
        return result
    }

    private fun skipInlineCode(content: String, marker: MatchResult, streaming: Boolean): Int {
        val end = marker.range.last + 1
        if (!marker.value.startsWith('`')) return end
        return Regex("(?<!`)" + marker.value + "(?!`)").find(content, end)?.range?.last?.plus(1)
            ?: if (streaming) content.length else end
    }

    private fun rawEnd(content: String, name: String, start: Int): Int? =
        Regex("</$name\\s*>", RegexOption.IGNORE_CASE).find(content, start)?.range?.last?.plus(1)

    private fun MatchResult.name(): String = groupValues[1].lowercase()

    private fun card(html: String, isSvg: Boolean) = MessagePiece.HtmlCard(
        html = html,
        title = title(html) ?: if (isSvg) "SVG 卡片" else "HTML 卡片",
        sourceLanguage = if (isSvg) "svg" else "html",
    )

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
