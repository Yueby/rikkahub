package me.rerere.rikkahub.ui.components.message.tools

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEach
import coil3.compose.AsyncImage
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.jsonPrimitive
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.rikkahub.ui.components.richtext.CodeHighlightText
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowRight01
import me.rerere.hugeicons.stroke.Book02
import me.rerere.hugeicons.stroke.ChartColumn
import me.rerere.hugeicons.stroke.ChartLineData01
import me.rerere.hugeicons.stroke.ChartScatter
import me.rerere.hugeicons.stroke.Clipboard
import me.rerere.hugeicons.stroke.Eraser
import me.rerere.hugeicons.stroke.File02
import me.rerere.hugeicons.stroke.GlobalSearch
import me.rerere.hugeicons.stroke.MagicWand01
import me.rerere.hugeicons.stroke.Message02
import me.rerere.hugeicons.stroke.QuillWrite01
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.Search01
import me.rerere.hugeicons.stroke.Calendar03
import me.rerere.hugeicons.stroke.CalendarAdd01
import me.rerere.hugeicons.stroke.SmartPhone01
import me.rerere.hugeicons.stroke.Time02
import me.rerere.hugeicons.stroke.VolumeHigh
import me.rerere.rikkahub.R
import me.rerere.rikkahub.Screen
import me.rerere.rikkahub.data.ai.tools.MemoryToolNames
import me.rerere.rikkahub.data.ai.tools.SKILL_SERVER_ARGUMENT
import me.rerere.rikkahub.data.ai.tools.WORKSPACE_PRESENT_FILE_TOOL_NAME
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.event.AppEvent
import me.rerere.rikkahub.enhancement.settingsagent.cleanCompactTargetName
import me.rerere.rikkahub.enhancement.settingsagent.compactRedactedQuery
import me.rerere.rikkahub.enhancement.settingsagent.extractCompactFileName
import me.rerere.rikkahub.enhancement.settingsagent.formatCompactSkillTarget
import me.rerere.rikkahub.enhancement.settingsagent.redactFreeTextSecrets
import me.rerere.rikkahub.data.event.AppEventBus
import me.rerere.rikkahub.data.repository.MemoryRepository
import me.rerere.rikkahub.data.repository.memoryId
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.components.ui.Favicon
import me.rerere.rikkahub.ui.components.ui.FaviconRow
import me.rerere.rikkahub.ui.components.ui.cardGroupItemShape
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.modifier.shimmer
import me.rerere.rikkahub.utils.JsonInstantPretty
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.rikkahub.utils.openUrl
import me.rerere.rikkahub.utils.toLocalString
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import org.koin.compose.koinInject
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/**
 * 记忆库工具: 标题按读/写/删区分, 摘要显示操作的文件路径, 点路径跳到该文件的详情页
 */
class MemoryFileToolUI(override val toolName: String) : ToolUIRenderer {
    override val genericTitleRes: Int? = when (toolName) {
        MemoryToolNames.READ -> R.string.chat_message_tool_read_memory
        MemoryToolNames.LIST -> R.string.chat_message_tool_list_memory
        MemoryToolNames.WRITE, MemoryToolNames.STR_REPLACE, MemoryToolNames.APPEND -> R.string.chat_message_tool_edit_memory
        MemoryToolNames.DELETE -> R.string.chat_message_tool_delete_memory
        else -> null
    }

    override fun icon(context: ToolUIContext): ImageVector = when (toolName) {
        MemoryToolNames.READ, MemoryToolNames.LIST -> HugeIcons.Book02
        MemoryToolNames.DELETE -> HugeIcons.Eraser
        else -> HugeIcons.QuillWrite01
    }

    @Composable
    override fun title(context: ToolUIContext): String =
        memoryToolTitle(toolName, context.arguments)
            ?: stringResource(R.string.chat_message_tool_call_generic, toolName)

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val action = title(context)
        val target = extractCompactFileName(paths(context).singleOrNull())
        val read = context.memoryRead ?: return toolRowTitle(action, target)
        val total = read.found.size + read.missing.size
        val count = if (total > 1 || total == 1 && target == null) "${read.found.size}/$total" else null
        val missed = read.missing.size.takeIf { it > 0 }?.let { "${stringResource(R.string.ex_reliability_prefix_missed)} $it" }
        return toolRowTitle(action, count, missed, target)
    }

    // memory_read 的 path 是数组, 其余工具是单个路径
    private fun paths(context: ToolUIContext): List<String> =
        when (val path = context.arguments.jsonObjectOrNull?.get("path")) {
            is JsonArray -> path.mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull }
            else -> listOfNotNull(path?.jsonPrimitiveOrNull?.contentOrNull)
        }

    override fun hasSummary(context: ToolUIContext): Boolean = paths(context).isNotEmpty()

    @Composable
    override fun Summary(context: ToolUIContext) {
        context.memoryRead?.let { read ->
            val total = read.found.size + read.missing.size
            if (total > 1) {
                Text(
                    text = "${read.found.size}/$total",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        FileLinks(context, showAll = false)
    }

    @Composable
    internal fun FileLinks(context: ToolUIContext, showAll: Boolean) {
        val read = context.memoryRead
        val paths = if (showAll && read != null) read.found + read.missing else paths(context)
        if (paths.isEmpty()) return
        val navController = LocalNavController.current
        val visible = if (showAll) paths else paths.take(MAX_SUMMARY_PATHS)
        // 参数还在生成时路径可能不完整; 删掉的文件没有详情可看
        val memoryId = context.assistant?.memoryId
            ?.takeIf { !context.loading && toolName != MemoryToolNames.DELETE }
        Column {
            visible.fastForEach { path ->
                val missing = read?.missing?.contains(path) == true
                Row(
                    modifier = Modifier
                        .clip(MaterialTheme.shapes.small)
                        .clickable(enabled = memoryId != null && !missing) {
                            memoryId?.let { navController.navigate(Screen.MemoryFile(it, path)) }
                        }
                        .padding(vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = path,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .shimmer(isLoading = context.loading),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (missing) {
                        Text(
                            text = stringResource(R.string.memory_file_page_missing),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    } else if (memoryId != null) {
                        Icon(
                            imageVector = HugeIcons.ArrowRight01,
                            contentDescription = null,
                            modifier = Modifier.size(12.dp),
                            tint = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                        )
                    }
                }
            }
            if (paths.size > visible.size) {
                Text(
                    text = "+${paths.size - visible.size}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                )
            }
        }
    }

    companion object {
        private const val MAX_SUMMARY_PATHS = 5

        val all = listOf(
            MemoryToolNames.READ,
            MemoryToolNames.WRITE,
            MemoryToolNames.STR_REPLACE,
            MemoryToolNames.APPEND,
            MemoryToolNames.DELETE,
            MemoryToolNames.LIST,
        ).map(::MemoryFileToolUI)
    }
}

/** 记忆库工具的标题, 聊天消息与导出图片共用; 不是记忆库工具时返回 null */
@Composable
internal fun memoryToolTitle(toolName: String, arguments: JsonElement?): String? = when (toolName) {
    MemoryToolNames.READ -> stringResource(R.string.chat_message_tool_read_memory)
    MemoryToolNames.LIST -> stringResource(R.string.chat_message_tool_list_memory)
    MemoryToolNames.WRITE -> if (arguments.getStringContent("if_version") == MemoryRepository.NEW_FILE_VERSION) {
        stringResource(R.string.chat_message_tool_create_memory)
    } else {
        stringResource(R.string.chat_message_tool_edit_memory)
    }

    MemoryToolNames.STR_REPLACE, MemoryToolNames.APPEND -> stringResource(R.string.chat_message_tool_edit_memory)
    MemoryToolNames.DELETE -> stringResource(R.string.chat_message_tool_delete_memory)
    else -> null
}

@Composable
private fun compactSearchTitle(action: String, count: Int?, query: String? = null): String =
    toolRowTitle(
        action,
        count?.let { stringResource(R.string.chat_message_tool_search_results_count, it) },
        compactRedactedQuery(query),
    )

/**
 * 网络搜索: 标题固定为动作, 摘要显示查询词、answer 与结果数, 详情为结果列表
 */
object SearchWebToolUI : ToolUIRenderer {
    override val toolName: String = "search_web"

    override val genericTitleRes: Int = R.string.tool_ui_search_web_default

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Search01

    private fun queryOf(context: ToolUIContext): String? =
        context.arguments.getStringContent("query")
            ?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)

    @Composable
    override fun title(context: ToolUIContext): String =
        stringResource(genericTitleRes)

    private fun items(context: ToolUIContext): JsonArray? =
        context.content?.jsonObjectOrNull?.get("items") as? JsonArray

    @Composable
    override fun compactTitle(context: ToolUIContext): String = compactSearchTitle(
        stringResource(genericTitleRes),
        items(context)?.size,
        context.arguments.getStringContent("query"),
    )

    override fun hasSummary(context: ToolUIContext): Boolean =
        queryOf(context) != null ||
            context.content.getStringContent("answer") != null ||
            items(context) != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        queryOf(context)?.let { query ->
            ToolQueryLine(query = query)
        }
        context.content.getStringContent("answer")?.let { answer ->
            Text(
                text = answer,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.shimmer(isLoading = context.loading),
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        items(context)?.let { items ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (items.isNotEmpty()) FaviconRow(
                    urls = items.mapNotNull { it.getStringContent("url") },
                    size = 18.dp,
                )
                Text(
                    text = stringResource(R.string.chat_message_tool_search_results_count, items.size),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val content = context.content
        if (content == null) {
            DefaultToolPreview(context = context)
            return
        }
        SearchWebPreview(toolContext = context, arguments = context.arguments, content = content)
    }
}

/**
 * 网页抓取: 摘要显示 URL, 详情为各网页的 Markdown 内容
 */
object ScrapeWebToolUI : ToolUIRenderer {
    override val toolName: String = "scrape_web"

    override val genericTitleRes: Int = R.string.chat_message_tool_scrape_web

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.GlobalSearch

    @Composable
    override fun title(context: ToolUIContext): String =
        stringResource(R.string.chat_message_tool_scrape_web)

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val pages = context.content?.jsonObjectOrNull?.get("urls") as? JsonArray
        // 仅展示域名，避免把网址中的凭据、查询参数或路径带入单行摘要。
        val url = pages?.firstOrNull().getStringContent("url") ?: context.arguments.getStringContent("url")
        val host = url?.toHttpUrlOrNull()?.host
        return compactSearchTitle(title(context), pages?.size?.takeUnless { it == 1 && host != null }, host)
    }

    private fun summaryUrls(context: ToolUIContext): List<String> {
        val fromContent = (context.content?.jsonObjectOrNull?.get("urls") as? JsonArray)
            ?.mapNotNull { it.getStringContent("url")?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        if (fromContent.isNotEmpty()) return fromContent
        val fromArgArray = (context.arguments.jsonObjectOrNull?.get("urls") as? JsonArray)
            ?.mapNotNull { it.jsonPrimitiveOrNull?.contentOrNull?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        if (fromArgArray.isNotEmpty()) return fromArgArray
        return listOfNotNull(context.arguments.getStringContent("url")?.trim()?.takeIf(String::isNotEmpty))
    }

    override fun hasSummary(context: ToolUIContext): Boolean =
        summaryUrls(context).isNotEmpty()

    @Composable
    override fun Summary(context: ToolUIContext) {
        val urls = summaryUrls(context)
        val firstUrl = urls.firstOrNull()?.let(::redactFreeTextSecrets) ?: return
        val label = if (urls.size > 1) "$firstUrl (+${urls.size - 1})" else firstUrl
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val content = context.content
        if (content == null) {
            DefaultToolPreview(context = context)
            return
        }
        ScrapeWebPreview(toolContext = context, content = content)
    }
}

/**
 * 获取时间信息
 */
object GetTimeInfoToolUI : ToolUIRenderer {
    override val toolName: String = "get_time_info"

    override val genericTitleRes: Int = R.string.chat_message_tool_get_time

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Time02

    @Composable
    override fun title(context: ToolUIContext): String =
        stringResource(R.string.chat_message_tool_get_time)
}

/**
 * 剪贴板: 按 action 区分读/写标题
 */
object ClipboardToolUI : ToolUIRenderer {
    private const val ACTION_READ = "read"
    private const val ACTION_WRITE = "write"

    override val toolName: String = "clipboard_tool"

    override val genericTitleRes: Int = R.string.assistant_page_local_tools_clipboard_title

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Clipboard

    @Composable
    override fun title(context: ToolUIContext): String =
        when (context.arguments.getStringContent("action")) {
            ACTION_READ -> stringResource(R.string.chat_message_tool_clipboard_read)
            ACTION_WRITE -> stringResource(R.string.chat_message_tool_clipboard_write)
            else -> stringResource(genericTitleRes)
        }
}

/**
 * 文本转语音: 摘要显示朗读文本与重播按钮
 */
object TextToSpeechToolUI : ToolUIRenderer {
    override val toolName: String = "text_to_speech"

    override val genericTitleRes: Int = R.string.assistant_page_local_tools_tts_title

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.VolumeHigh

    @Composable
    override fun title(context: ToolUIContext): String =
        stringResource(genericTitleRes)

    override fun hasSummary(context: ToolUIContext): Boolean =
        context.arguments.getStringContent("text") != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        val eventBus: AppEventBus = koinInject()
        val scope = rememberCoroutineScope()
        val text = context.arguments.getStringContent("text") ?: ""
        val displayText = remember(text) { redactFreeTextSecrets(text) }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = displayText,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            FilledTonalIconButton(
                onClick = { scope.launch { eventBus.emit(AppEvent.Speak(text)) } },
                modifier = Modifier.size(28.dp),
            ) {
                Icon(
                    imageVector = HugeIcons.Refresh01,
                    contentDescription = stringResource(R.string.tool_ui_replay),
                    modifier = Modifier.size(14.dp),
                )
            }
        }
    }
}

internal fun resolveSkillContextScope(
    rawName: String?,
    rawRelativePath: String?,
    rawServer: String? = null,
): ToolContextScope.Skill? {
    val skillName = cleanCompactTargetName(rawName) ?: return null
    val fileName = rawRelativePath
        ?.let(::redactFreeTextSecrets)
        ?.trim()
        ?.trim('/', '\\')
        ?.takeIf { it.isNotEmpty() && it != "SKILL.md" }
        ?.let(::extractCompactFileName)
        ?.takeUnless { it == "SKILL.md" }
    val server = cleanCompactTargetName(rawServer)
    return ToolContextScope.Skill(
        skillName = skillName,
        fileName = fileName,
        server = server,
    )
}

internal fun formatSkillTitleParts(
    scope: ToolContextScope.Skill?,
    inheritedContext: ToolContextScope?,
): Pair<String?, String?> {
    if (scope == null) return null to null
    val prev = inheritedContext as? ToolContextScope.Skill
    val sameSkill = prev != null && prev.skillName == scope.skillName && prev.server == scope.server
    val target = when {
        sameSkill && prev.fileName == scope.fileName -> null
        sameSkill && scope.fileName != null -> scope.fileName
        else -> formatCompactSkillTarget(scope.skillName, scope.fileName)
    }
    val server = scope.server.takeUnless { sameSkill }
    return target to server
}

/**
 * 技能调用: 标题固定为动作, 摘要显示技能名与来源
 */
object UseSkillToolUI : ToolUIRenderer {
    override val toolName: String = "use_skill"

    override val genericTitleRes: Int = R.string.tool_ui_use_skill_default

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        resolveSkillContextScope(
            rawName = context.arguments.getStringContent("name"),
            rawRelativePath = context.arguments.getStringContent("path"),
            rawServer = context.arguments.getStringContent(SKILL_SERVER_ARGUMENT),
        )

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.MagicWand01

    private fun targetLabel(context: ToolUIContext): ToolTargetLabel? {
        val scope = contextScope(context, settings = null) as? ToolContextScope.Skill
        val target = scope?.let { formatCompactSkillTarget(it.skillName, it.fileName) }
        val server = scope?.server ?: cleanCompactTargetName(context.arguments.getStringContent(SKILL_SERVER_ARGUMENT))
        return when {
            target != null -> ToolTargetLabel(primary = target, secondary = server)
            server != null -> ToolTargetLabel(primary = server)
            else -> null
        }
    }

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    override fun hasSummary(context: ToolUIContext): Boolean = targetLabel(context) != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        targetLabel(context)?.let { ToolTargetLine(target = it) }
    }
}

object SaveSkillToolUI : ToolUIRenderer {
    override val toolName: String = "save_skill"

    override val genericTitleRes: Int = R.string.tool_ui_save_skill_default

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        resolveSkillContextScope(
            rawName = context.arguments.getStringContent("name"),
            rawRelativePath = null,
        )

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.MagicWand01

    private fun targetName(context: ToolUIContext): String? =
        cleanCompactTargetName(context.arguments.getStringContent("name"))

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    override fun hasSummary(context: ToolUIContext): Boolean = targetName(context) != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        targetName(context)?.let { ToolTargetLine(target = ToolTargetLabel(primary = it)) }
    }
}

object PresentWorkspaceFileToolUI : ToolUIRenderer {
    override val toolName: String = WORKSPACE_PRESENT_FILE_TOOL_NAME

    override val genericTitleRes: Int = R.string.chat_message_tool_present_file

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        context.arguments.workspaceContextScope()

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.File02

    private fun fileName(context: ToolUIContext): String? {
        val path = context.content.getStringContent("path") ?: context.arguments.getStringContent("path")
        return extractCompactFileName(path)
    }

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String =
        compactFileTitle(stringResource(genericTitleRes), context)

    override fun hasSummary(context: ToolUIContext): Boolean =
        context.arguments.workspaceDisplayName() != null || fileName(context) != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        ToolWorkspaceTargetLine(
            workspaceName = context.arguments.workspaceDisplayName(),
            path = fileName(context),
            isPending = context.tool.isPending,
        )
    }
}

/**
 * 最近聊天: 标题固定, 摘要列出最近对话的标题
 */
object RecentChatsToolUI : ToolUIRenderer {
    override val toolName: String = "recent_chats"

    override val genericTitleRes: Int = R.string.chat_message_tool_recent_chats

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Message02

    @Composable
    override fun title(context: ToolUIContext): String =
        stringResource(R.string.chat_message_tool_recent_chats)

    @Composable
    override fun compactTitle(context: ToolUIContext): String =
        compactSearchTitle(title(context), (context.content as? JsonArray)?.size)

    private fun chats(context: ToolUIContext): List<JsonElement> =
        (context.content as? JsonArray) ?: emptyList()

    override fun hasSummary(context: ToolUIContext): Boolean = context.content is JsonArray

    @Composable
    override fun Summary(context: ToolUIContext) {
        val chats = chats(context)
        Text(
            text = stringResource(R.string.chat_message_tool_search_results_count, chats.size),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        val titles = chats.mapNotNull { it.getStringContent("title") }
        if (titles.isEmpty()) return
        Text(
            text = titles.joinToString(", "),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onPrimaryContainer,
            modifier = Modifier.shimmer(isLoading = context.loading),
            maxLines = 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/**
 * 对话历史搜索: 标题固定为动作, 摘要显示查询词与命中数
 */
object ConversationSearchToolUI : ToolUIRenderer {
    override val toolName: String = "conversation_search"

    override val genericTitleRes: Int = R.string.tool_ui_conversation_search_default

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Search01

    private fun queryOf(context: ToolUIContext): String? =
        context.arguments.getStringContent("query")
            ?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)

    @Composable
    override fun title(context: ToolUIContext): String =
        stringResource(genericTitleRes)

    @Composable
    override fun compactTitle(context: ToolUIContext): String = compactSearchTitle(
        stringResource(genericTitleRes),
        (context.content as? JsonArray)?.size,
        context.arguments.getStringContent("query"),
    )

    override fun hasSummary(context: ToolUIContext): Boolean =
        queryOf(context) != null || context.content is JsonArray

    @Composable
    override fun Summary(context: ToolUIContext) {
        queryOf(context)?.let { query ->
            ToolQueryLine(query = query)
        }
        val results = context.content as? JsonArray ?: return
        Text(
            text = stringResource(R.string.chat_message_tool_search_results_count, results.size),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

/**
 * 屏幕使用时间: 摘要显示总时长与用时最多的应用, 详情为按时长排序的应用列表 (带占比条);
 * 无权限时回退到默认 JSON 详情
 */
object GetScreenTimeToolUI : ToolUIRenderer {
    private const val SUMMARY_MAX_APPS = 3

    override val toolName: String = "get_screen_time"

    override val genericTitleRes: Int = R.string.chat_message_tool_screen_time

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.SmartPhone01

    @Composable
    override fun title(context: ToolUIContext): String =
        stringResource(R.string.chat_message_tool_screen_time)

    @Composable
    override fun compactTitle(context: ToolUIContext): String {
        val minutes = context.content?.jsonObjectOrNull?.get("total_minutes")?.jsonPrimitiveOrNull
            ?.longOrNull?.takeIf { it >= 0 } ?: return title(context)
        return "${title(context)} · ${formatMinutes(minutes)}"
    }

    private fun apps(context: ToolUIContext): List<JsonElement> =
        context.content?.jsonObjectOrNull?.get("apps")?.let { it as? JsonArray } ?: emptyList()

    private fun isNoPermission(context: ToolUIContext): Boolean =
        context.content.getStringContent("error") == "NO_PERMISSION"

    override fun hasSummary(context: ToolUIContext): Boolean =
        isNoPermission(context) || apps(context).isNotEmpty()

    @Composable
    override fun Summary(context: ToolUIContext) {
        if (isNoPermission(context)) {
            Text(
                text = stringResource(R.string.assistant_page_local_tools_screen_time_permission_required),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.error,
            )
            return
        }
        val apps = apps(context)
        if (apps.isEmpty()) return
        val totalMinutes = context.content?.jsonObjectOrNull?.get("total_minutes")
            ?.jsonPrimitiveOrNull?.longOrNull ?: 0
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.shimmer(isLoading = context.loading),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.tool_ui_screen_time_total),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = formatMinutes(totalMinutes),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
            }
            apps.take(SUMMARY_MAX_APPS).forEach { app ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = app.getStringContent("app_name")
                            ?: app.getStringContent("package") ?: "",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    Text(
                        text = formatMinutes(app.appMinutes()),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                    )
                }
            }
        }
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val apps = apps(context)
        if (apps.isEmpty()) {
            DefaultToolPreview(context = context)
            return
        }
        ScreenTimePreview(toolContext = context, content = context.content!!, apps = apps)
    }
}

object CalendarQueryToolUI : ToolUIRenderer {
    override val toolName: String = "calendar_query"

    override val genericTitleRes: Int = R.string.chat_message_tool_calendar_query

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.Calendar03

    @Composable
    override fun title(context: ToolUIContext): String =
        stringResource(R.string.chat_message_tool_calendar_query)

    @Composable
    override fun compactTitle(context: ToolUIContext): String =
        compactSearchTitle(stringResource(genericTitleRes), eventCount(context))

    private fun eventCount(context: ToolUIContext): Int? {
        val result = context.content?.jsonObjectOrNull
        return (result?.get("events") as? JsonArray)?.size
            ?: result?.get("count")?.jsonPrimitiveOrNull?.intOrNull?.takeIf { it >= 0 }
    }

    private fun events(context: ToolUIContext): List<JsonElement> =
        context.content?.jsonObjectOrNull?.get("events")?.let { it as? JsonArray } ?: emptyList()

    override fun hasSummary(context: ToolUIContext): Boolean = eventCount(context) != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        val events = events(context)
        val count = eventCount(context) ?: return
        Column(
            verticalArrangement = Arrangement.spacedBy(2.dp),
            modifier = Modifier.shimmer(isLoading = context.loading),
        ) {
            Text(
                text = stringResource(R.string.chat_message_tool_search_results_count, count),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
            )
            events.take(3).forEach { event ->
                val title = event.getStringContent("title") ?: return@forEach
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

object CalendarCreateToolUI : ToolUIRenderer {
    override val toolName: String = "calendar_create"

    override val genericTitleRes: Int = R.string.tool_ui_calendar_create_default

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.CalendarAdd01

    private fun eventTitle(context: ToolUIContext): String? =
        cleanCompactTargetName(context.arguments.getStringContent("title"))

    @Composable
    override fun title(context: ToolUIContext): String =
        stringResource(genericTitleRes)

    override fun hasSummary(context: ToolUIContext): Boolean = eventTitle(context) != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        eventTitle(context)?.let { ToolTargetLine(target = ToolTargetLabel(primary = it)) }
    }
}

object ChartDisplayToolUI : ToolUIRenderer {
    override val toolName: String = "chart_display"

    override val genericTitleRes: Int = R.string.chat_message_tool_chart_display

    override fun icon(context: ToolUIContext): ImageVector =
        when (context.arguments.getStringContent("style")) {
            "bar" -> HugeIcons.ChartColumn
            "scatter" -> HugeIcons.ChartScatter
            else -> HugeIcons.ChartLineData01
        }

    private fun chartTitle(context: ToolUIContext): String? =
        cleanCompactTargetName(context.arguments.getStringContent("title"))

    @Composable
    override fun title(context: ToolUIContext): String =
        stringResource(genericTitleRes)

    override fun hasSummary(context: ToolUIContext): Boolean = chartTitle(context) != null

    @Composable
    override fun Summary(context: ToolUIContext) {
        chartTitle(context)?.let { ToolTargetLine(target = ToolTargetLabel(primary = it)) }
    }
}

@Composable
private fun ScreenTimePreview(
    toolContext: ToolUIContext,
    content: JsonElement,
    apps: List<JsonElement>,
) {
    val totalMinutes = content.jsonObjectOrNull?.get("total_minutes")
        ?.jsonPrimitiveOrNull?.longOrNull ?: 0
    val maxAppMs = apps.maxOfOrNull { it.appMs() }?.takeIf { it > 0 } ?: 1L
    val visibleApps = remember(apps) {
        apps.filter { (it.getStringContent("app_name") ?: it.getStringContent("package")) != null }
    }
    LazyColumn(
        modifier = Modifier
            .toolDetailSize()
            .padding(16.dp),
    ) {
        item {
            ToolDetailHeader(
                renderer = GetScreenTimeToolUI,
                context = toolContext,
                title = GetScreenTimeToolUI.title(toolContext),
                showToolName = false,
            )
            Spacer(modifier = Modifier.height(12.dp))
        }
        item {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(20.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.tool_ui_screen_time_total),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = formatMinutes(totalMinutes),
                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                    val begin = content.getStringContent("start")
                    val finish = content.getStringContent("end")
                    if (begin != null && finish != null) {
                        Text(
                            text = "${formatRangeTime(begin)} – ${formatRangeTime(finish)}",
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
            if (visibleApps.isNotEmpty()) {
                Spacer(modifier = Modifier.height(10.dp))
            }
        }
        itemsIndexed(visibleApps) { index, app ->
            val name = app.getStringContent("app_name")
                ?: app.getStringContent("package") ?: return@itemsIndexed
            if (index > 0) {
                Spacer(modifier = Modifier.height(2.dp))
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardGroupItemShape(index = index, count = visibleApps.size),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = name,
                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.Medium),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = formatMinutes(app.appMinutes()),
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    LinearProgressIndicator(
                        progress = { (app.appMs().toFloat() / maxAppMs).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}

/** 读取单个应用条目的前台时长 (毫秒) */
private fun JsonElement.appMs(): Long =
    jsonObjectOrNull?.get("total_ms")?.jsonPrimitiveOrNull?.longOrNull ?: 0

/** 读取单个应用条目的前台时长 (分钟) */
private fun JsonElement.appMinutes(): Long =
    jsonObjectOrNull?.get("total_minutes")?.jsonPrimitiveOrNull?.longOrNull ?: (appMs() / 60000)

private val SCREEN_TIME_RANGE_FORMATTER: DateTimeFormatter =
    DateTimeFormatter.ofPattern("MM-dd HH:mm")

/**
 * 将工具返回的 ISO 时间字符串格式化为 "MM-dd HH:mm", 解析失败时原样返回.
 *
 * 工具用 ZonedDateTime.toString() 输出, 区域 ID 时会带 "[Asia/Shanghai]" 后缀,
 * 故优先用 ZonedDateTime.parse, 再回退到 offset / 本地日期时间.
 */
private fun formatRangeTime(iso: String): String = runCatching {
    ZonedDateTime.parse(iso).format(SCREEN_TIME_RANGE_FORMATTER)
}.recoverCatching {
    OffsetDateTime.parse(iso).format(SCREEN_TIME_RANGE_FORMATTER)
}.recoverCatching {
    LocalDateTime.parse(iso).format(SCREEN_TIME_RANGE_FORMATTER)
}.getOrDefault(iso)

/** 将分钟数格式化为 "Xh Ym" / "Xh" / "Ym" */
private fun formatMinutes(minutes: Long): String {
    val h = minutes / 60
    val m = minutes % 60
    return when {
        h > 0 && m > 0 -> "${h}h ${m}m"
        h > 0 -> "${h}h"
        else -> "${m}m"
    }
}

@Composable
private fun SearchWebPreview(
    toolContext: ToolUIContext,
    arguments: JsonElement,
    content: JsonElement,
) {
    val context = LocalContext.current
    val rawItems = content.jsonObject["items"]?.jsonArray ?: emptyList()
    val visibleItems = remember(rawItems) {
        rawItems.filter {
            it.getStringContent("url") != null &&
                it.getStringContent("title") != null &&
                it.getStringContent("text") != null
        }
    }
    val answer = content.getStringContent("answer")
    val query = arguments.getStringContent("query")?.trim()?.takeIf { it.isNotEmpty() }?.let(::redactFreeTextSecrets)
    val parameters = arguments.jsonObjectOrNull?.entries?.filter { it.key != "query" }.orEmpty()
    val images = content.jsonObject["images"]?.jsonArray
        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
        ?.filter { it.isNotBlank() }
        ?: emptyList()

    LazyColumn(
        modifier = Modifier
            .toolDetailSize()
            .padding(16.dp),
    ) {
        item {
            ToolDetailHeader(
                renderer = SearchWebToolUI,
                context = toolContext,
                title = SearchWebToolUI.title(toolContext),
                showToolName = false,
            )
            Spacer(modifier = Modifier.height(12.dp))
        }

        if (query != null || parameters.isNotEmpty()) {
            item {
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (query != null) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) {
                            ToolQueryLine(
                                query = query,
                                maxLines = Int.MAX_VALUE,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            )
                        }
                    }

                    if (parameters.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            parameters.forEach { (name, value) ->
                                val displayValue = when (value) {
                                    is JsonArray -> value.joinToString(", ") {
                                        it.jsonPrimitiveOrNull?.contentOrNull ?: it.toString()
                                    }
                                    else -> value.jsonPrimitiveOrNull?.contentOrNull ?: value.toString()
                                }
                                Surface(
                                    shape = RoundedCornerShape(8.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                                ) {
                                    Text(
                                        text = "$name: ${redactFreeTextSecrets(displayValue)}",
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }

        if (answer != null) {
            item {
                Card(
                    shape = RoundedCornerShape(20.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    )
                ) {
                    MarkdownBlock(
                        content = answer,
                        modifier = Modifier
                            .padding(14.dp)
                            .fillMaxWidth(),
                        style = MaterialTheme.typography.bodySmall
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }

        if (images.isNotEmpty()) {
            item {
                LazyRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    items(images) { imageUrl ->
                        AsyncImage(
                            model = imageUrl,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .height(120.dp)
                                .width(160.dp)
                                .clip(RoundedCornerShape(12.dp))
                                .clickable { context.openUrl(imageUrl) },
                        )
                    }
                }
                Spacer(modifier = Modifier.height(10.dp))
            }
        }

        if (visibleItems.isNotEmpty()) {
            itemsIndexed(visibleItems) { index, item ->
                val url = item.getStringContent("url") ?: return@itemsIndexed
                val title = item.getStringContent("title") ?: return@itemsIndexed
                val text = item.getStringContent("text") ?: return@itemsIndexed
                val publishedDate = item.getStringContent("publishedDate")?.takeIf { it.isNotBlank() }
                val dateLabel = remember(publishedDate) {
                    publishedDate?.let { value ->
                        runCatching {
                            LocalDate.parse(value, DateTimeFormatter.ISO_DATE_TIME)
                        }.recoverCatching {
                            LocalDate.parse(value, DateTimeFormatter.ISO_DATE)
                        }.getOrNull()?.toLocalString(includeYear = true) ?: value
                    }
                }

                if (index > 0) {
                    Spacer(modifier = Modifier.height(2.dp))
                }
                Surface(
                    onClick = { context.openUrl(url) },
                    modifier = Modifier.fillMaxWidth(),
                    shape = cardGroupItemShape(index = index, count = visibleItems.size),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 10.dp, horizontal = 14.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Favicon(
                            url = url,
                            modifier = Modifier.size(22.dp)
                        )
                        Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text(
                                text = title,
                                style = MaterialTheme.typography.titleSmall,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (dateLabel != null) {
                                Text(
                                    text = dateLabel,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            Text(
                                text = text,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            Text(
                                text = url,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                            )
                        }
                    }
                }
            }
        } else {
            item {
                CodeHighlightText(
                    code = JsonInstantPretty.encodeToString(content),
                    language = "json",
                    fontSize = 12.sp
                )
            }
        }
    }
}

@Composable
private fun ScrapeWebPreview(
    toolContext: ToolUIContext,
    content: JsonElement,
) {
    val urls = content.jsonObject["urls"]?.jsonArray ?: emptyList()

    LazyColumn(
        modifier = Modifier
            .toolDetailSize()
            .padding(16.dp),
    ) {
        item {
            ToolDetailHeader(
                renderer = ScrapeWebToolUI,
                context = toolContext,
                title = ScrapeWebToolUI.title(toolContext),
                showToolName = false,
            )
            if (urls.isNotEmpty()) {
                Spacer(modifier = Modifier.height(12.dp))
            }
        }

        itemsIndexed(urls) { index, url ->
            val urlObject = url.jsonObject
            val pageUrl = (urlObject["url"]?.jsonPrimitive?.content ?: "").let(::redactFreeTextSecrets)
            val pageContent = urlObject["content"]?.jsonPrimitive?.content ?: ""
            if (index > 0) {
                Spacer(modifier = Modifier.height(2.dp))
            }
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = cardGroupItemShape(index = index, count = urls.size),
                color = MaterialTheme.colorScheme.surfaceContainer,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (pageUrl.isNotBlank()) {
                        Text(
                            text = pageUrl,
                            style = MaterialTheme.typography.labelSmall.copy(
                                fontFamily = FontFamily.Monospace,
                                fontWeight = FontWeight.Medium,
                            ),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.fillMaxWidth(),
                        )
                    }
                    MarkdownBlock(
                        content = pageContent,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
        }
    }
}
