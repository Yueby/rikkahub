package me.rerere.rikkahub.enhancement.settingsagent

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.FileEdit
import me.rerere.hugeicons.stroke.Internet
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.message.tools.ToolCompactEditPreview
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRenderer
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.theme.semanticColors

internal object ExtensionEditToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.EXTENSION_EDIT

    override val genericTitleRes: Int = R.string.ex_agent_edit_extension

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileEdit

    @Composable
    override fun title(context: ToolUIContext): String {
        val label = extensionEditLabel(context)
        return if (label != null) {
            stringResource(R.string.ex_agent_edit_extension_id, label)
        } else {
            stringResource(R.string.ex_agent_edit_extension)
        }
    }

    @Composable
    override fun compactTitle(context: ToolUIContext): String = formatCompactAgentTextEditTitle(
        action = stringResource(R.string.ex_agent_edit_extension),
        context = context,
    )

    @Composable
    override fun compactEditPreview(context: ToolUIContext): ToolCompactEditPreview? =
        remember(context.arguments, context.content) {
            val target = compactExtensionTarget(context)
            val diff = extractFirstCompactAgentEditDiff(context.arguments)
            ToolCompactEditPreview(
                target = target,
                removedLine = diff?.removedLine,
                addedLine = diff?.addedLine,
            ).takeUnless { it.isEmpty }
        }

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (context.content.editErrorText() != null) return true
        if (context.tool.isPending) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        val args = context.arguments.jsonObjectOrNull
        val content = context.content?.jsonObjectOrNull
        return !args?.editStrField("id").isNullOrBlank() ||
            !content?.editStrField("id").isNullOrBlank() ||
            (args?.get("edits") as? JsonArray)?.isNotEmpty() == true ||
            args?.containsKey("capabilities") == true ||
            args?.containsKey("permissions") == true
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        val id = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            extractCompleteExtensionId(context)
        }
        val parsed = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseAgentTextEdits(context)
        }
        val grants = remember(context.arguments, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseExtensionEditGrants(context)
        }
        val diffPath = remember(id) { "${id ?: "extension"}.js" }

        AgentTextEditSummary(
            context = context,
            parsed = parsed,
            diffPath = diffPath,
            metaHeader = {
                AgentTextEditMetaHeader(
                    targetChip = id,
                    parsed = parsed,
                )
            },
            extraHeader = grants?.let { value ->
                { ExtensionEditGrants(grants = value) }
            },
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val id = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            extractCompleteExtensionId(context)
        }
        val parsed = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseAgentTextEdits(context)
        }
        val grants = remember(context.arguments, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseExtensionEditGrants(context)
        }
        val diffPath = remember(id) { "${id ?: "extension"}.js" }

        AgentTextEditPreview(
            renderer = this,
            context = context,
            parsed = parsed,
            diffPath = diffPath,
            metaHeader = {
                AgentTextEditMetaHeader(
                    targetChip = id,
                    parsed = parsed,
                )
            },
            extraHeader = grants?.let { value ->
                { ExtensionEditGrants(grants = value) }
            },
        )
    }
}

private data class ExtensionEditPermissionsUpdate(
    val kv: Boolean?,
    val allowedDomains: List<String>?,
)

private data class ExtensionEditGrantDeclaration(
    val capabilities: List<String>?,
    val permissions: ExtensionEditPermissionsUpdate?,
)

private fun extensionEditLabel(context: ToolUIContext): String? =
    context.content?.jsonObjectOrNull?.editStrField("name")?.takeIf { it.isNotBlank() }
        ?.let(::redactFreeTextSecrets) ?: extractCompleteExtensionId(context)

private fun extractCompleteExtensionId(context: ToolUIContext): String? {
    val fromContent = context.content?.jsonObjectOrNull?.editStrField("id")?.takeIf { it.isNotBlank() }
    if (fromContent != null) return redactFreeTextSecrets(fromContent)
    if (isStreamingIncompleteEditArgs(context)) return null
    return context.arguments.jsonObjectOrNull?.editStrField("id")?.takeIf { it.isNotBlank() }
        ?.let(::redactFreeTextSecrets)
}

private fun parseExtensionEditGrants(context: ToolUIContext): ExtensionEditGrantDeclaration? {
    if (isStreamingIncompleteEditArgs(context)) return null
    val args = context.arguments.jsonObjectOrNull ?: return null

    val capabilities = if ("capabilities" in args) {
        (args["capabilities"] as? JsonArray)?.mapNotNull { item ->
            (item as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
                ?.let(::redactFreeTextSecrets)
        }
    } else {
        null
    }

    val permissionsObj = if ("permissions" in args) {
        args["permissions"]?.jsonObjectOrNull
    } else {
        null
    }
    val permissions = permissionsObj?.let { perm ->
        val kv = if ("kv" in perm) perm["kv"]?.jsonPrimitiveOrNull?.booleanOrNull else null
        val allowedDomains = if ("allowedDomains" in perm) {
            (perm["allowedDomains"] as? JsonArray)?.mapNotNull { item ->
                (item as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }
                    ?.let(::redactFreeTextSecrets)
            }
        } else {
            null
        }
        if (kv != null || allowedDomains != null) {
            ExtensionEditPermissionsUpdate(kv = kv, allowedDomains = allowedDomains)
        } else {
            null
        }
    }

    if (capabilities == null && permissions == null) return null
    return ExtensionEditGrantDeclaration(
        capabilities = capabilities,
        permissions = permissions,
    )
}

@Composable
private fun ExtensionEditGrants(grants: ExtensionEditGrantDeclaration) {
    val capabilities = grants.capabilities
    val permissions = grants.permissions
    if (capabilities == null && permissions == null) return

    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (!capabilities.isNullOrEmpty()) {
            Text(
                text = stringResource(R.string.ex_agent_capabilities, capabilities.joinToString(", ")),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (permissions != null) {
            if (permissions.kv == true) {
                StatusPill(
                    text = stringResource(R.string.ex_agent_kv_permission),
                    containerColor = MaterialTheme.semanticColors.warning.container,
                    contentColor = MaterialTheme.semanticColors.warning.foreground,
                )
            }

            val domains = permissions.allowedDomains.orEmpty()
            if (domains.isNotEmpty()) {
                Surface(
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = HugeIcons.Internet,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp),
                        )
                        Text(
                            text = stringResource(R.string.ex_agent_domain_permissions, domains.joinToString(", ")),
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}
