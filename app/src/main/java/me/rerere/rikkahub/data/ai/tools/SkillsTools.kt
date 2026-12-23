package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.MessageRole
import me.rerere.ai.core.Tool
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.skills.SkillFrontmatterParser
import me.rerere.rikkahub.data.skills.SkillManager
import me.rerere.rikkahub.data.skills.SkillMetadata
import me.rerere.rikkahub.data.skills.SkillPaths
import java.io.IOException

// 与 Agent Skills 规范的 description 上限一致
private const val MAX_SKILL_DESCRIPTION_LENGTH = 1024

fun createSkillTools(
    enabledSkills: Set<String>,
    allSkills: List<SkillMetadata>,
    hasLocalRootfs: Boolean = false,
): List<Tool> {
    val available = allSkills.filter { it.name in enabledSkills && !it.disableModelInvocation }
    if (available.isEmpty()) return emptyList()

    return listOf(
        Tool(
            name = "use_skill",
            description = """
                Load and apply a skill to get specialized instructions or capabilities.
                Call this tool when the user's request matches one of the available skills.
            """.trimIndent(),
            systemPrompt = { _, _ ->
                buildString {
                    appendLine("**Skills**")
                    appendLine(
                        "You have access to the following skills. Use the `use_skill` tool to load a skill's instructions when the user's request matches."
                    )
                    if (!hasLocalRootfs) {
                        appendLine(
                            "Skills are stored on the user's device. Use `use_skill` to read SKILL.md and its linked relative files. The app does not mount /skills on SSH hosts."
                        )
                    }
                    appendLine("<available_skills>")
                    available.forEach { skill ->
                        appendLine("  <skill>")
                        // 技能可能来自第三方导入，转义并限长，防止 name/description 闭合标签注入任意系统提示
                        appendLine("    <name>${skill.name.escapeXml()}</name>")
                        appendLine(
                            "    <description>${skill.description.take(
                                MAX_SKILL_DESCRIPTION_LENGTH
                            ).escapeXml()}</description>"
                        )
                        appendLine("  </skill>")
                    }
                    append("</available_skills>")
                    appendLine()
                }
            },
            parameters = {
                InputSchema.Obj(
                    properties = buildJsonObject {
                        put("name", buildJsonObject {
                            put("type", "string")
                            put("description", "The name of the skill to use")
                        })
                        put("path", buildJsonObject {
                            put("type", "string")
                            put(
                                "description",
                                "Optional relative path to a file inside the skill directory. Omit to read the default SKILL.md instructions. Only use paths extracted from Markdown links in the SKILL.md content. Do NOT guess or infer paths."
                            )
                        })
                    },
                    required = listOf("name")
                )
            },
            execute = {
                val name = it.jsonObject["name"]?.jsonPrimitive?.content
                    ?: error("name is required")
                // 模型可能照抄系统提示中转义后的名称，两种形式都接受
                val skill = available.firstOrNull { skill -> skill.name == name || skill.name.escapeXml() == name }
                    ?: error("Skill '$name' is not available. Available skills: ${available.joinToString { it.name }}")
                val path = it.jsonObject["path"]?.jsonPrimitive?.content
                val content = if (path.isNullOrBlank()) {
                    require(skill.skillFile.exists()) { "Skill '$name' not found" }
                    skill.readInstructions()
                } else {
                    val target = SkillPaths.resolveSkillFile(skill.skillDir, path)
                        ?: error("Path '$path' is outside the skill directory")
                    require(target.exists()) { "File '$path' not found in skill '$name'" }
                    target.readText()
                }
                listOf(UIMessagePart.Text(content))
            }
        )
    )
}

internal fun createSaveSkillTool(skillManager: SkillManager) = Tool(
    name = "save_skill",
    description = "Create or update a UTF-8 text file in a user skill on the device, with user approval. " +
        "Write SKILL.md first, with frontmatter containing the matching name and a description.",
    parameters = {
        InputSchema.Obj(
            properties = buildJsonObject {
                put("name", buildJsonObject {
                    put("type", "string")
                    put("description", "Skill directory name: 1–64 lowercase letters, digits, or hyphens")
                })
                put("path", buildJsonObject {
                    put("type", "string")
                    put("description", "Relative file path within the skill. Defaults to SKILL.md")
                })
                put("content", buildJsonObject {
                    put("type", "string")
                    put("description", "Non-blank UTF-8 text (up to 256 KiB)")
                })
            },
            required = listOf("name", "content"),
        )
    },
    needsApproval = { true },
    execute = {
        val arguments = it.jsonObject
        val name = arguments["name"]?.jsonPrimitive?.contentOrNull ?: error("name is required")
        val path = arguments["path"]?.jsonPrimitive?.contentOrNull ?: "SKILL.md"
        val content = arguments["content"]?.jsonPrimitive?.contentOrNull ?: error("content is required")
        val created = withContext(Dispatchers.IO) { skillManager.writeSkillFile(name, path, content) }
        listOf(UIMessagePart.Text(buildJsonObject {
            put("name", name)
            put("path", path)
            put("status", if (created) "created" else "updated")
            if (created) put("note", "Enable this skill for your assistant from the Skills tab.")
        }.toString()))
    },
)

internal const val EXPLICIT_SKILL_INVOCATION_METADATA_KEY = "explicit_skill_invocation"

internal fun List<UIMessagePart>.withConfirmedExplicitSkillInvocation(
    enabledSkills: Set<String>,
): List<UIMessagePart> {
    val first = firstOrNull() as? UIMessagePart.Text ?: return this
    val cleanedMetadata = first.metadata
        ?.filterKeys { it != EXPLICIT_SKILL_INVOCATION_METADATA_KEY }
        ?.takeIf { it.isNotEmpty() }
        ?.let(::JsonObject)
    val matched = if (enabledSkills.isNotEmpty() && first.text.startsWith('/')) {
        enabledSkills.filter { skill ->
            first.text.startsWith("/$skill") &&
                (first.text.length == skill.length + 1 || first.text[skill.length + 1].isWhitespace())
        }.maxByOrNull(String::length)
    } else {
        null
    }
    val updatedMetadata = if (matched != null) {
        JsonObject(cleanedMetadata.orEmpty() + (EXPLICIT_SKILL_INVOCATION_METADATA_KEY to JsonPrimitive(matched)))
    } else {
        cleanedMetadata
    }
    if (updatedMetadata == first.metadata) return this
    return listOf(first.copy(metadata = updatedMetadata)) + drop(1)
}

internal fun List<UIMessage>.withExplicitSkillInvocations(
    rawMessages: List<UIMessage>,
    enabledSkills: Set<String>,
    findSkill: (String) -> SkillMetadata?,
): List<UIMessage> {
    if (enabledSkills.isEmpty()) return this
    val commands = rawMessages.mapNotNull { message ->
        if (message.role != MessageRole.USER || message.isSynthetic || message.isContextCheckpoint) {
            return@mapNotNull null
        }
        val first = message.parts.firstOrNull() as? UIMessagePart.Text ?: return@mapNotNull null
        val name = (first.metadata?.get(EXPLICIT_SKILL_INVOCATION_METADATA_KEY) as? JsonPrimitive)
            ?.contentOrNull
            ?.takeIf { it in enabledSkills }
            ?: return@mapNotNull null
        message.id to name
    }.toMap()
    if (commands.isEmpty()) return this

    val instructions = commands.values.distinct().associateWith { name ->
        try {
            findSkill(name)?.readInstructions()?.takeIf(String::isNotBlank)
        } catch (_: IOException) {
            null
        }
    }
    return map { message ->
        val name = commands[message.id] ?: return@map message
        val body = instructions[name] ?: return@map message
        message.copy(
            parts = message.parts + UIMessagePart.Text("Skill explicitly requested by the user: $name\n\n$body")
        )
    }
}

private fun SkillMetadata.readInstructions(): String = SkillFrontmatterParser.extractBody(skillFile.readText())

private fun String.escapeXml(): String = buildString(length) {
    for (c in this@escapeXml) {
        when (c) {
            '&' -> append("&amp;")
            '<' -> append("&lt;")
            '>' -> append("&gt;")
            else -> append(c)
        }
    }
}
