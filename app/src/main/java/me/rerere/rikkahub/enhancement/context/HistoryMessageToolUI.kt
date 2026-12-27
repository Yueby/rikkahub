package me.rerere.rikkahub.enhancement.context

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.TransactionHistory
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRenderer
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull

object ReadHistoryMessageToolUI : ToolUIRenderer {
    override val toolName: String = READ_HISTORY_MESSAGE_TOOL_NAME

    override val genericTitleRes: Int = R.string.ex_context_history_lookup

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.TransactionHistory

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(R.string.ex_context_history_lookup)

    private fun messageId(context: ToolUIContext): String? =
        context.arguments.jsonObjectOrNull
            ?.get("messageId")
            ?.jsonPrimitiveOrNull
            ?.contentOrNull
            ?.takeIf { it.isNotBlank() }

    private fun offset(context: ToolUIContext): Int =
        context.arguments.jsonObjectOrNull
            ?.get("offset")
            ?.jsonPrimitiveOrNull
            ?.intOrNull
            ?.coerceAtLeast(0)
            ?: 0

    override fun hasSummary(context: ToolUIContext): Boolean = messageId(context) != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        val id = messageId(context) ?: return
        val offset = offset(context)
        val shortId = if (id.length > 12) "#${id.take(8)}" else id
        val summary = if (offset > 0) stringResource(R.string.ex_context_history_offset, shortId, offset) else shortId
        Text(
            text = summary,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.85f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
