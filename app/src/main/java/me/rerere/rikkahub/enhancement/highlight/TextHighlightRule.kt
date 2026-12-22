package me.rerere.rikkahub.enhancement.highlight

import kotlinx.serialization.Serializable
import me.rerere.rikkahub.R

@Serializable
data class SymbolPair(
    val open: String,
    val close: String,
)

@Serializable
data class TextHighlightRule(
    val id: String,
    val name: String,
    val enabled: Boolean = true,
    val pairs: List<SymbolPair> = emptyList(),
    val lightColorHex: String = "#9A5D10",
    val darkColorHex: String = "#EFC06E",
    val bold: Boolean = false,
    val italic: Boolean = false,
    val includeSymbols: Boolean = true,
    val maxSpanChars: Int = 800,
) {
    internal val builtinNameRes: Int?
        get() = when (id) {
            "dialogue" -> R.string.ex_highlight_dialogue.takeIf { name.isEmpty() || name == "台词引号" }
            "square_cn" -> R.string.ex_highlight_square_brackets.takeIf { name.isEmpty() || name == "方头括号" }
            "paren_cn" -> R.string.ex_highlight_parentheses.takeIf { name.isEmpty() || name == "圆括号" }
            "book_cn" -> R.string.ex_highlight_book_title.takeIf { name.isEmpty() || name == "书名号" }
            "special_cn" -> R.string.ex_highlight_special_quotes.takeIf { name.isEmpty() || name == "六角与双引号" }
            else -> null
        }

    fun activeColorHex(dark: Boolean): String =
        normalizeHexColor(if (dark) darkColorHex else lightColorHex)
            ?: if (dark) "#EFC06E" else "#9A5D10"
}

@Serializable
data class TextHighlightConfig(
    val enabled: Boolean = false,
    val rules: List<TextHighlightRule> = defaultTextHighlightRules(),
    /** Empty means apply to all assistants; non-empty restricts highlighting to the listed assistant IDs. */
    val assistantIds: Set<String> = emptySet(),
) {
    internal fun isActiveInChat(inConversation: Boolean, assistantId: String?): Boolean =
        inConversation && isActiveForAssistant(assistantId)

    fun isActiveForAssistant(assistantId: String?): Boolean {
        if (!enabled) return false
        if (assistantIds.isEmpty()) return true
        return assistantId != null && assistantId in assistantIds
    }
}

fun defaultTextHighlightRules(): List<TextHighlightRule> = listOf(
    TextHighlightRule(
        id = "dialogue",
        name = "",
        enabled = true,
        pairs = listOf(
            SymbolPair("“", "”"),
            SymbolPair("「", "」"),
            SymbolPair("\"", "\""),
        ),
        lightColorHex = "#9A5D10",
        darkColorHex = "#EFC06E",
    ),
    TextHighlightRule(
        id = "square_cn",
        name = "",
        enabled = true,
        pairs = listOf(SymbolPair("【", "】")),
        lightColorHex = "#A83B74",
        darkColorHex = "#F08CC0",
    ),
    TextHighlightRule(
        id = "paren_cn",
        name = "",
        enabled = true,
        pairs = listOf(SymbolPair("（", "）")),
        lightColorHex = "#1D6FA5",
        darkColorHex = "#74BEEF",
    ),
    TextHighlightRule(
        id = "book_cn",
        name = "",
        enabled = true,
        pairs = listOf(SymbolPair("《", "》")),
        lightColorHex = "#4965B5",
        darkColorHex = "#9BB4FF",
    ),
    TextHighlightRule(
        id = "special_cn",
        name = "",
        enabled = true,
        pairs = listOf(
            SymbolPair("〔", "〕"),
            SymbolPair("『", "』"),
        ),
        lightColorHex = "#267B5A",
        darkColorHex = "#6FD6A8",
    ),
)

private val HEX_6_RE = Regex("^#?([0-9a-fA-F]{6})$")

fun normalizeHexColor(raw: String): String? {
    val match = HEX_6_RE.matchEntire(raw.trim()) ?: return null
    return "#${match.groupValues[1].uppercase()}"
}

fun parseHexColorArgb(raw: String, fallback: Long): Long {
    val hex = normalizeHexColor(raw)?.removePrefix("#") ?: return fallback
    val rgb = hex.toLongOrNull(16) ?: return fallback
    return 0xFF000000L or rgb
}

/**
 * Parses user-entered symbol pairs separated by spaces or commas:
 * - 2-character token like `【】`, `“”`, `()`, `✦✦` -> open = first char, close = second char
 * - explicit separator token like `<<|>>` -> open = `<<`, close = `>>`
 * - even-length token like `<<>>` -> split in half
 */
fun parseSymbolPairsInput(raw: String): List<SymbolPair> = raw
    .trim()
    .split(Regex("""[\s,，、]+"""))
    .mapNotNull { token ->
        val t = token.trim()
        when {
            t.isEmpty() -> null
            '|' in t -> {
                val parts = t.split('|', limit = 2)
                if (parts[0].isNotEmpty() && parts[1].isNotEmpty()) SymbolPair(parts[0], parts[1]) else null
            }
            t.length >= 2 && t.length % 2 == 0 -> {
                val mid = t.length / 2
                SymbolPair(t.substring(0, mid), t.substring(mid))
            }
            else -> null
        }
    }
    .distinct()

fun formatSymbolPairs(pairs: List<SymbolPair>): String = pairs.joinToString(" ") { pair ->
    if (pair.open.length == pair.close.length) "${pair.open}${pair.close}" else "${pair.open}|${pair.close}"
}
