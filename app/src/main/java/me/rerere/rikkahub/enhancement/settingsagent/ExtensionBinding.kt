package me.rerere.rikkahub.enhancement.settingsagent

import kotlinx.coroutines.sync.Mutex
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.enhancement.extensions.ExtensionKind
import me.rerere.rikkahub.enhancement.extensions.ExtensionRepository
import me.rerere.rikkahub.enhancement.extensions.InstalledExtension

internal fun checkNewExtensionBindings(
    before: Settings,
    after: Settings,
    installed: List<InstalledExtension>,
    allowSensitiveWrites: Boolean,
) {
    val previous = before.assistants.associate { it.id to it.enabledExtensionIds }
    for (assistant in after.assistants) {
        for (id in assistant.enabledExtensionIds - previous[assistant.id].orEmpty()) {
            val project = requireNotNull(installed.find { it.manifest.id == id }) { "Unknown extension: $id" }
            require(project.manifest.kind == ExtensionKind.SCRIPT) { "A library cannot be bound to an assistant" }
            checkExtensionPermissions(project.manifest, allowSensitiveWrites)
        }
    }
}

internal fun createExtensionBindTool(
    extensions: ExtensionRepository,
    policy: SettingsAgentPolicyStore,
    mutationLock: Mutex,
    updateCurrentChat: suspend (String, Boolean) -> Unit,
) = tool(
    SettingsAgentToolNames.EXTENSION_BIND,
    "Bind (bound=true) or unbind one QuickJS script in this conversation only. " +
        "Copy id, revision, capabilities and all permissions from extension_get. Enable globally via extension_upsert first. " +
        "For future chats change the assistant's enabledExtensionIds via settings_patch. New tools apply next turn.",
    mutationLock,
    extensionGrantProperties + mapOf(
        "id" to buildJsonObject { put("type", "string") },
        "revision" to buildJsonObject { put("type", "string") },
        "bound" to buildJsonObject { put("type", "boolean") },
    ),
    listOf("id", "revision", "capabilities", "permissions", "bound"),
) { input ->
    val id = input.requireText("id")
    val bound = requireNotNull(input.flag("bound")) { "Missing bound" }
    val project = extensions.withBindingSnapshot { installed ->
        val current = requireNotNull(installed.find { it.manifest.id == id }) { "Unknown extension: $id" }
        current.checkAgentProjectRevision(input.requireText("revision"))
        require(current.manifest.kind == ExtensionKind.SCRIPT) { "A library cannot be bound to a chat" }
        require(!bound || current.enabled) { "Enable the script via extension_upsert first" }
        requireAgentExtensionGrants(id, current, input, policy, explicit = true)
        updateCurrentChat(id, bound)
        current
    }
    buildJsonObject {
        put("id", id)
        put("name", extensionPreviewText(project.manifest.name, 120))
        put("bound", bound)
        put("scope", "current_chat")
    }
}
