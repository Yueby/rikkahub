package me.rerere.rikkahub.enhancement.highlight

/**
 * Syntax-aware Markdown prose highlighter for paired punctuation rules.
 *
 * Scans prose line-by-line while skipping fenced code blocks, inline code spans, LaTeX math,
 * inline HTML tags/comments, and Markdown link/image destinations. Outputs balanced inline
 * `<span style="...">` wrappers consumed natively by BetterText's MarkdownCss parser.
 */
object MarkdownTextHighlighter {
    private val FENCE_START_RE = Regex("""^ {0,3}(`{3,}|~{3,})""")
    private val STREAMING_ASYMMETRIC_OPENERS = setOf("“", "「", "『", "【", "（", "《", "〔")

    private data class CompiledPair(
        val open: String,
        val close: String,
        val rule: TextHighlightRule,
        val styleAttr: String,
    )

    private data class CompiledIndex(
        val byFirstChar: Map<Char, List<CompiledPair>>,
    )

    fun highlight(
        content: String,
        config: TextHighlightConfig,
        dark: Boolean,
        streaming: Boolean = false,
    ): String {
        if (!config.enabled || content.isEmpty()) return content
        val index = compile(config.rules, dark)
        if (index.byFirstChar.isEmpty()) return content

        val out = StringBuilder(content.length + 64)
        var i = 0
        var fenceChar = '\u0000'
        var fenceLen = 0
        var inDisplayMathBlock = false
        var bracketMathEnd = -1
        var noBracketCloser = false

        while (i < content.length) {
            val lineEnd = content.indexOf('\n', i).let { if (it < 0) content.length else it }
            val hasNewline = lineEnd < content.length
            val line = content.substring(i, lineEnd)
            val isLastLine = !hasNewline

            if (fenceLen > 0) {
                out.append(line)
                if (isClosingFence(line, fenceChar, fenceLen)) {
                    fenceLen = 0
                    fenceChar = '\u0000'
                }
            } else {
                val fenceMatch = if (bracketMathEnd > i) null else FENCE_START_RE.find(line)
                if (fenceMatch != null) {
                    val marker = fenceMatch.groupValues[1]
                    fenceChar = marker[0]
                    fenceLen = marker.length
                    out.append(line)
                } else if (bracketMathEnd <= i && line.trim() == "$$") {
                    inDisplayMathBlock = !inDisplayMathBlock
                    out.append(line)
                } else if (inDisplayMathBlock) {
                    out.append(line)
                } else if ("\\[" !in line && line.none { it in index.byFirstChar }) {
                    out.append(line)
                } else {
                    val protectedPrefix = (bracketMathEnd - i).coerceIn(0, line.length)
                    val protected = computeProtectedRanges(line, protectedPrefix) { from ->
                        if (noBracketCloser) {
                            -1
                        } else {
                            val close = findClosingSlashMath(content, i + from, content.length, ']')
                            noBracketCloser = close < 0
                            if (close < 0) {
                                -1
                            } else {
                                bracketMathEnd = close + 2
                                (bracketMathEnd - i).coerceAtMost(line.length)
                            }
                        }
                    }
                    out.append(
                        highlightSlice(line, 0, line.length, index, protected, streaming && isLastLine, depth = 0)
                    )
                }
            }

            if (hasNewline) out.append('\n')
            i = lineEnd + 1
        }
        return out.toString()
    }

    private fun compile(rules: List<TextHighlightRule>, dark: Boolean): CompiledIndex {
        val grouped = HashMap<Char, MutableList<CompiledPair>>()
        for (rule in rules) {
            if (!rule.enabled) continue
            val style = buildStyleAttr(rule, dark)
            for (pair in rule.pairs) {
                if (pair.open.isEmpty() || pair.close.isEmpty()) continue
                grouped.getOrPut(pair.open[0]) { ArrayList(2) }
                    .add(CompiledPair(pair.open, pair.close, rule, style))
            }
        }
        // Prefer longer opening symbols first when prefixes overlap (e.g. `<<` before `<`).
        for (bucket in grouped.values) {
            if (bucket.size > 1) bucket.sortByDescending { it.open.length }
        }
        return CompiledIndex(grouped)
    }

    private fun buildStyleAttr(rule: TextHighlightRule, dark: Boolean): String = buildString {
        append("color:")
        append(rule.activeColorHex(dark))
        if (rule.bold) append(";font-weight:bold")
        if (rule.italic) append(";font-style:italic")
    }

    private fun isClosingFence(line: String, fenceChar: Char, fenceLen: Int): Boolean {
        var idx = 0
        var leadingSpaces = 0
        while (idx < line.length && line[idx] == ' ' && leadingSpaces < 3) {
            idx++
            leadingSpaces++
        }
        var count = 0
        while (idx < line.length && line[idx] == fenceChar) {
            idx++
            count++
        }
        if (count < fenceLen) return false
        while (idx < line.length) {
            if (line[idx] != ' ' && line[idx] != '\t' && line[idx] != '\r') return false
            idx++
        }
        return true
    }

    private fun highlightSlice(
        line: String,
        start: Int,
        end: Int,
        index: CompiledIndex,
        protected: BooleanArray,
        allowUnclosedTail: Boolean,
        depth: Int,
    ): String {
        if (start >= end || depth > 4) return line.substring(start, end)
        val out = StringBuilder(end - start + 32)
        var i = start
        while (i < end) {
            if (protected[i]) {
                out.append(line[i])
                i++
                continue
            }
            if (line[i] == '\\' && i + 1 < end) {
                out.append(line[i]).append(line[i + 1])
                i += 2
                continue
            }

            val matched = findOpeningPairAt(line, i, end, index, protected)
            if (matched != null) {
                val contentStart = i + matched.open.length
                val limitEnd = minOf(end, contentStart + matched.rule.maxSpanChars.coerceAtLeast(32))
                val closeIdx = findClosingIndex(line, contentStart, limitEnd, matched, protected)
                if (closeIdx >= 0) {
                    val innerText = highlightSlice(
                        line = line,
                        start = contentStart,
                        end = closeIdx,
                        index = index,
                        protected = protected,
                        allowUnclosedTail = false,
                        depth = depth + 1,
                    )
                    appendSpan(out, matched, innerText, closed = true)
                    i = closeIdx + matched.close.length
                    continue
                } else if (
                    allowUnclosedTail &&
                    matched.open != matched.close &&
                    matched.open in STREAMING_ASYMMETRIC_OPENERS &&
                    contentStart < end
                ) {
                    val innerText = highlightSlice(
                        line = line,
                        start = contentStart,
                        end = end,
                        index = index,
                        protected = protected,
                        allowUnclosedTail = true,
                        depth = depth + 1,
                    )
                    appendSpan(out, matched, innerText, closed = false)
                    return out.toString()
                }
            }

            out.append(line[i])
            i++
        }
        return out.toString()
    }

    private fun appendSpan(
        out: StringBuilder,
        pair: CompiledPair,
        innerHtml: String,
        closed: Boolean,
    ) {
        if (pair.rule.includeSymbols) {
            out.append("<span style=\"")
            out.append(pair.styleAttr)
            out.append("\">")
            out.append(pair.open)
            out.append(innerHtml)
            if (closed) out.append(pair.close)
            out.append("</span>")
        } else {
            out.append(pair.open)
            out.append("<span style=\"")
            out.append(pair.styleAttr)
            out.append("\">")
            out.append(innerHtml)
            out.append("</span>")
            if (closed) out.append(pair.close)
        }
    }

    private fun findOpeningPairAt(
        line: String,
        index: Int,
        end: Int,
        indexMap: CompiledIndex,
        protected: BooleanArray,
    ): CompiledPair? {
        val candidates = indexMap.byFirstChar[line[index]] ?: return null
        for (pair in candidates) {
            val len = pair.open.length
            if (index + len > end) continue
            if (!line.regionMatches(index, pair.open, 0, len)) continue
            var anyProtected = false
            for (k in index until index + len) {
                if (protected[k]) {
                    anyProtected = true
                    break
                }
            }
            if (!anyProtected) return pair
        }
        return null
    }

    private fun findClosingIndex(
        line: String,
        from: Int,
        end: Int,
        pair: CompiledPair,
        protected: BooleanArray,
    ): Int {
        val symmetric = pair.open == pair.close
        val openLen = pair.open.length
        val closeLen = pair.close.length
        var nestedDepth = 1
        var i = from
        while (i < end) {
            if (protected[i]) {
                i++
                continue
            }
            if (line[i] == '\\' && i + 1 < end) {
                i += 2
                continue
            }
            if (symmetric) {
                if (i + closeLen <= end && line.regionMatches(i, pair.close, 0, closeLen) &&
                    !anyProtected(protected, i, i + closeLen)
                ) {
                    return if (i > from) i else -1
                }
            } else {
                if (i + openLen <= end && line.regionMatches(i, pair.open, 0, openLen) &&
                    !anyProtected(protected, i, i + openLen)
                ) {
                    nestedDepth++
                    i += openLen
                    continue
                }
                if (i + closeLen <= end && line.regionMatches(i, pair.close, 0, closeLen) &&
                    !anyProtected(protected, i, i + closeLen)
                ) {
                    nestedDepth--
                    if (nestedDepth == 0) return if (i > from) i else -1
                    i += closeLen
                    continue
                }
            }
            i++
        }
        return -1
    }

    private fun anyProtected(protected: BooleanArray, start: Int, end: Int): Boolean {
        for (k in start until end) {
            if (protected[k]) return true
        }
        return false
    }

    /**
     * Marks character indices that belong to inline code spans, LaTeX math spans, inline HTML tags/comments,
     * or Markdown link/image destinations `](...)` so punctuation highlighting never alters syntax tokens.
     */
    private fun computeProtectedRanges(
        line: String,
        protectedPrefix: Int,
        closeBracketMath: (Int) -> Int,
    ): BooleanArray {
        val n = line.length
        val mask = BooleanArray(n)
        val linkEnds by lazy(LazyThreadSafetyMode.NONE) { indexLinkDestinationEnds(line) }
        var noInlineMathCloser = false
        mark(mask, 0, protectedPrefix)
        var i = protectedPrefix
        while (i < n) {
            val ch = line[i]
            // Escaped character
            if (ch == '\\' && i + 1 < n) {
                val end = when (line[i + 1]) {
                    '(' -> if (noInlineMathCloser) {
                        -1
                    } else {
                        val close = findClosingSlashMath(line, i + 2, n, ')')
                        noInlineMathCloser = close < 0
                        if (close < 0) -1 else close + 2
                    }
                    '[' -> closeBracketMath(i + 2)
                    else -> -1
                }
                if (end >= 0) {
                    mark(mask, i, end)
                    i = end
                    continue
                }
                i += 2
                continue
            }
            // Inline code span (`...` or ``...``)
            if (ch == '`') {
                var ticks = 0
                while (i + ticks < n && line[i + ticks] == '`') ticks++
                val close = findClosingBackticks(line, i + ticks, ticks)
                if (close >= 0) {
                    mark(mask, i, close + ticks)
                    i = close + ticks
                    continue
                }
                i += ticks
                continue
            }
            // Inline math ($...$ or $$...$$)
            if (ch == '$') {
                val isDouble = i + 1 < n && line[i + 1] == '$'
                val delimLen = if (isDouble) 2 else 1
                val bodyStart = i + delimLen
                if (bodyStart < n && (isDouble || !line[bodyStart].isWhitespace())) {
                    val close = findClosingMath(line, bodyStart, isDouble)
                    if (close >= 0) {
                        mark(mask, i, close + delimLen)
                        i = close + delimLen
                        continue
                    }
                }
                i += delimLen
                continue
            }
            // Inline HTML comment or tag (<tag ...>, </tag>, <!-- ... -->)
            if (ch == '<' && i + 1 < n) {
                val next = line[i + 1]
                if (line.startsWith("<!--", i)) {
                    val close = line.indexOf("-->", i + 4)
                    if (close >= 0) {
                        mark(mask, i, close + 3)
                        i = close + 3
                        continue
                    }
                } else if (next in 'a'..'z' || next in 'A'..'Z' || next == '/') {
                    val close = findHtmlTagEnd(line, i + 1)
                    if (close >= 0) {
                        mark(mask, i, close + 1)
                        i = close + 1
                        continue
                    }
                }
            }
            // Markdown link/image destination: ](...)
            if (ch == ']' && i + 1 < n && line[i + 1] == '(') {
                val close = linkEnds[i + 2]
                if (close >= 0) {
                    mark(mask, i + 1, close + 1)
                    i = close + 1
                    continue
                }
            }
            i++
        }
        return mask
    }

    private fun findClosingSlashMath(text: String, from: Int, end: Int, closer: Char): Int {
        var i = from
        while (i + 1 < end) {
            if (text[i] == '\\') {
                if (text[i + 1] == closer) return i
                i += 2
            } else {
                i++
            }
        }
        return -1
    }

    private fun findClosingBackticks(line: String, from: Int, count: Int): Int {
        var i = from
        val n = line.length
        while (i < n) {
            if (line[i] == '`') {
                var run = 0
                while (i + run < n && line[i + run] == '`') run++
                if (run == count) return i
                i += run
            } else {
                i++
            }
        }
        return -1
    }

    private fun findClosingMath(line: String, from: Int, isDouble: Boolean): Int {
        var i = from
        val n = line.length
        while (i < n) {
            if (line[i] == '\\' && i + 1 < n) {
                i += 2
                continue
            }
            if (line[i] == '$') {
                if (isDouble) {
                    if (i + 1 < n && line[i + 1] == '$') return i
                } else {
                    if (i > from && !line[i - 1].isWhitespace()) return i
                }
            }
            i++
        }
        return -1
    }

    private fun findHtmlTagEnd(line: String, from: Int): Int {
        var i = from
        val limit = minOf(line.length, from + 512)
        if (i >= limit) return -1
        if (line[i] == '/') {
            i++
            if (i >= limit || (line[i] !in 'a'..'z' && line[i] !in 'A'..'Z')) return -1
        }
        // Tag name: ASCII letters/digits/hyphen/colon (covers HTML tags and autolinks like <https://...>)
        val nameStart = i
        while (i < limit &&
            (line[i] in 'a'..'z' || line[i] in 'A'..'Z' || line[i] in '0'..'9' || line[i] == '-' || line[i] == ':')) {
            i++
        }
        if (i == nameStart) return -1
        if (i < limit && line[i] !in charArrayOf('>', '/', ' ', '\t')) return -1

        var quote = '\u0000'
        while (i < limit) {
            val c = line[i]
            if (quote != '\u0000') {
                if (c == quote) quote = '\u0000'
            } else {
                when {
                    c == '"' || c == '\'' -> quote = c
                    c == '>' -> return i
                    c == '<' -> return -1
                    // Reject non-ASCII prose characters outside quotes (e.g. `a<b “台词” c>d`).
                    c.code > 0x7E -> return -1
                }
            }
            i++
        }
        return -1
    }

    private fun indexLinkDestinationEnds(line: String): IntArray {
        val escaped = BooleanArray(line.length)
        var i = 0
        while (i < line.length) {
            if (line[i] == '\\' && i + 1 < line.length) {
                escaped[i + 1] = true
                i += 2
            } else {
                i++
            }
        }
        // Each suffix points to its first unmatched closing parenthesis outside quotes.
        val ends = IntArray(line.length + 1) { -1 }
        var singleQuote = -1
        var doubleQuote = -1
        for (position in line.indices.reversed()) {
            ends[position] = if (escaped[position]) {
                ends[position + 1]
            } else {
                when (line[position]) {
                    ')' -> position
                    '(' -> ends[position + 1].let { if (it < 0) -1 else ends[it + 1] }
                    '\'' -> (if (singleQuote < 0) -1 else ends[singleQuote + 1]).also { singleQuote = position }
                    '"' -> (if (doubleQuote < 0) -1 else ends[doubleQuote + 1]).also { doubleQuote = position }
                    else -> ends[position + 1]
                }
            }
        }
        return ends
    }

    private fun mark(mask: BooleanArray, start: Int, endExclusive: Int) {
        for (idx in start until endExclusive.coerceAtMost(mask.size)) {
            mask[idx] = true
        }
    }
}
