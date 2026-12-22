package me.rerere.rikkahub.enhancement.extensions

import androidx.compose.ui.text.TextRange
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Code
import me.rerere.rikkahub.ui.components.ai.completion.ChatCompletionContext
import me.rerere.rikkahub.ui.components.ai.completion.ChatCompletionItem
import me.rerere.rikkahub.ui.components.ai.completion.ChatCompletionList
import me.rerere.rikkahub.ui.components.ai.completion.ChatCompletionProvider
import java.io.IOException

data class RegisteredExtensionCommand(
    val extensionId: String,
    val extensionName: String,
    val spec: ExtensionCommandSpec,
)

sealed interface ExtensionCommandOutcome {
    data object NotMatched : ExtensionCommandOutcome
    data class Executed(
        val extensionId: String,
        val extensionName: String,
        val commandName: String,
        val output: String,
        val isError: Boolean,
    ) : ExtensionCommandOutcome

    data class Ambiguous(
        val commandName: String,
        val args: String,
        val candidates: List<RegisteredExtensionCommand>,
    ) : ExtensionCommandOutcome

    data class Unavailable(val target: String, val reason: String) : ExtensionCommandOutcome {
        internal companion object {
            const val REPOSITORY_ERROR = "扩展仓库读取失败，已阻止发送至模型"
            const val NOT_INSTALLED = "扩展未安装"
            const val GLOBALLY_DISABLED = "扩展已全局停用"
            const val CHAT_DISABLED = "当前对话未启用此扩展"
            const val CAPABILITY_MISSING = "扩展未声明命令能力"
            const val COMMAND_MISSING = "扩展未提供此命令"
        }
    }
}

object ExtensionCommandRunner {
    suspend fun listCommands(repo: ExtensionRepository, enabledIds: Set<String>): List<RegisteredExtensionCommand> =
        repo.selected(enabledIds, ExtensionCapability.COMMANDS).flatMap { extension ->
            extension.manifest.commands.map {
                RegisteredExtensionCommand(extension.manifest.id, extension.manifest.name, it)
            }
        }

    fun parseSlashInput(rawText: String): Pair<String, String>? {
        if (!rawText.startsWith('/')) return null
        val separator = rawText.indexOfFirst(Char::isWhitespace).let { if (it < 0) rawText.length else it }
        val target = rawText.substring(1, separator)
        val name = target.substringAfter(':')
        if (!extensionCommandPattern.matches(name)) return null
        if (':' in target && !extensionIdPattern.matches(target.substringBefore(':'))) return null
        val whitespace = rawText.getOrNull(separator)
        if (':' !in target && (whitespace == '\r' || whitespace == '\n')) return null
        return target to rawText.substring(separator).trim()
    }

    suspend fun tryExecute(
        repo: ExtensionRepository,
        enabledIds: Set<String>,
        rawText: String,
        conversationId: String? = null,
        assistantId: String? = null,
    ): ExtensionCommandOutcome {
        val (target, args) = parseSlashInput(rawText) ?: return ExtensionCommandOutcome.NotMatched
        val name = target.substringAfter(':')
        val explicitId = target.substringBefore(':', missingDelimiterValue = "")
        val installed = try {
            repo.listInstalled()
        } catch (_: IOException) {
            return ExtensionCommandOutcome.Unavailable("/$target", ExtensionCommandOutcome.Unavailable.REPOSITORY_ERROR)
        } catch (_: IllegalArgumentException) {
            return ExtensionCommandOutcome.Unavailable("/$target", ExtensionCommandOutcome.Unavailable.REPOSITORY_ERROR)
        }
        val matches = if (explicitId.isNotEmpty()) {
            val extension = installed.firstOrNull { it.manifest.id == explicitId }
            val reason = when {
                extension == null -> ExtensionCommandOutcome.Unavailable.NOT_INSTALLED
                !extension.enabled -> ExtensionCommandOutcome.Unavailable.GLOBALLY_DISABLED
                explicitId !in enabledIds -> ExtensionCommandOutcome.Unavailable.CHAT_DISABLED
                ExtensionCapability.COMMANDS !in extension.manifest.capabilities -> ExtensionCommandOutcome.Unavailable.CAPABILITY_MISSING
                extension.manifest.commands.none { it.name == name } -> ExtensionCommandOutcome.Unavailable.COMMAND_MISSING
                else -> null
            }
            if (reason != null) return ExtensionCommandOutcome.Unavailable("/$target", reason)
            listOf(checkNotNull(extension))
        } else {
            installed.filter { extension ->
                extension.enabled && extension.manifest.id in enabledIds &&
                    ExtensionCapability.COMMANDS in extension.manifest.capabilities &&
                    extension.manifest.commands.any { it.name == name }
            }
        }
        if (matches.isEmpty()) return ExtensionCommandOutcome.NotMatched
        if (matches.size > 1) {
            val candidates = matches.map { extension ->
                RegisteredExtensionCommand(
                    extension.manifest.id,
                    extension.manifest.name,
                    extension.manifest.commands.first { it.name == name },
                )
            }
            return ExtensionCommandOutcome.Ambiguous(name, args, candidates)
        }
        val extension = matches.single()
        val result = repo.runtime.runCommand(extension, name, args, conversationId, assistantId)
        return ExtensionCommandOutcome.Executed(
            extension.manifest.id,
            extension.manifest.name,
            name,
            if (result.ok) result.output.orEmpty() else result.error.orEmpty(),
            isError = !result.ok,
        )
    }
}

class ExtensionCommandCompletionProvider(
    private val repository: ExtensionRepository,
    private val enabledExtensionIds: () -> Set<String>,
) : ChatCompletionProvider {
    override val id = "extension-commands"

    override suspend fun complete(context: ChatCompletionContext): ChatCompletionList? {
        if (!context.text.startsWith('/') || context.hasSelection || context.cursor < 1) return null
        val end = context.text.indexOfFirst(Char::isWhitespace).let { if (it < 0) context.text.length else it }
        if (context.cursor > end) return null
        val query = context.text.substring(1, context.cursor)
        val commands = ExtensionCommandRunner.listCommands(repository, enabledExtensionIds())
        val counts = commands.groupingBy { it.spec.name }.eachCount()
        val items = commands.mapNotNull { command ->
            val name = command.spec.name
            val qualified = "${command.extensionId}:$name"
            if (!name.contains(query) && !qualified.contains(query)) return@mapNotNull null
            val target = if (counts.getValue(name) > 1) qualified else name
            ChatCompletionItem(
                label = "/$target",
                insertText = "/$target ",
                detail = listOf(command.spec.usage, command.spec.description).filter(String::isNotBlank)
                    .joinToString(" · ").ifBlank { command.extensionName },
                icon = HugeIcons.Code,
                sortScore = if (name.startsWith(query) || qualified.startsWith(query)) 1 else 0,
            )
        }
        val replacementEnd = if (context.text.getOrNull(end) == ' ') end + 1 else end
        return items.takeIf { it.isNotEmpty() }?.let {
            ChatCompletionList(id, TextRange(0, replacementEnd), it.sortedByDescending(ChatCompletionItem::sortScore))
        }
    }
}
