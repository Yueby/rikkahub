package me.rerere.rikkahub.enhancement.extensions

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject

@Serializable
data class ExtensionManifest(
    val id: String,
    val name: String,
    val version: String = "1.0.0",
    val description: String = "",
    val author: String = "",
    val entry: String = "main.js",
    val capabilities: Set<ExtensionCapability> = emptySet(),
    val permissions: ExtensionPermissions = ExtensionPermissions(),
    val tools: List<ExtensionToolSpec> = emptyList(),
    val commands: List<ExtensionCommandSpec> = emptyList(),
    val homepage: String = "",
    val updateUrl: String = "",
)

@Serializable
enum class ExtensionCapability {
    @SerialName("render")
    RENDER,

    @SerialName("tools")
    TOOLS,

    @SerialName("prompt")
    PROMPT,

    @SerialName("after_response")
    AFTER_RESPONSE,

    @SerialName("card_actions")
    CARD_ACTIONS,

    @SerialName("commands")
    COMMANDS,
}

@Serializable
data class ExtensionCommandSpec(
    val name: String,
    val description: String = "",
    val usage: String = "",
)

@Serializable
data class ExtensionPermissions(
    val kv: Boolean = false,
    val allowedDomains: List<String> = emptyList(),
)

@Serializable
data class ExtensionToolSpec(
    val name: String,
    val description: String,
    val parameters: JsonObject = buildJsonObject {},
    val required: List<String> = emptyList(),
)

data class InstalledExtension(
    val manifest: ExtensionManifest,
    val enabled: Boolean,
    val scriptSource: String,
    val installedAt: Long,
)

// A trailing underscore on the ID can overlap the tool namespace separator.
internal val extensionIdPattern = Regex("^(?!.*__)[a-z0-9][a-z0-9_-]{0,46}[a-z0-9-]$")
internal val extensionToolNamePattern = Regex("^(?!.*__)[a-z0-9_]{1,40}$")
internal val extensionCommandPattern = Regex("^[a-z0-9][a-z0-9_-]{0,31}$")
