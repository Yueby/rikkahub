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
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import me.rerere.ai.ui.ToolApprovalState
import me.rerere.common.http.jsonObjectOrNull
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.FileEdit
import me.rerere.hugeicons.stroke.Internet
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.message.tools.ToolCompactEditPreview
import me.rerere.rikkahub.ui.components.message.tools.ToolContextScope
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLabel
import me.rerere.rikkahub.ui.components.message.tools.ToolTargetLine
import me.rerere.rikkahub.ui.components.message.tools.ToolUIContext
import me.rerere.rikkahub.ui.components.message.tools.ToolUIRenderer
import me.rerere.rikkahub.utils.jsonPrimitiveOrNull
import me.rerere.ui.theme.semanticColors

internal object ExtensionEditToolUI : ToolUIRenderer {
    override val toolName: String = SettingsAgentToolNames.EXTENSION_EDIT

    override val genericTitleRes: Int = R.string.ex_agent_edit_extension

    override fun needsOutputForContextScope(arguments: JsonElement): Boolean = true

    override fun contextScope(context: ToolUIContext, settings: Settings?): ToolContextScope? =
        resolveExtensionContextScope(context)

    override fun icon(context: ToolUIContext): ImageVector = HugeIcons.FileEdit

    @Composable
    override fun title(context: ToolUIContext): String = stringResource(genericTitleRes)

    @Composable
    override fun title(context: ToolUIContext, inheritedContext: ToolContextScope?): String =
        title(context)

    @Composable
    override fun compactTitle(context: ToolUIContext): String = formatCompactAgentTextEditTitle(
        action = stringResource(R.string.ex_agent_edit_extension),
        context = context,
    )

    @Composable
    override fun compactEditPreview(context: ToolUIContext): ToolCompactEditPreview? {
        val target = remember(context.arguments, context.content) {
            val base = compactExtensionTarget(context)
            val relPath = extractExtensionEditRelativePath(context)
            listOfNotNull(base, relPath).joinToString(" · ").ifBlank { null }
        }
        val diff = rememberFirstCompactAgentEditDiff(context.arguments)
        return ToolCompactEditPreview(
            target = target,
            removedLine = diff?.removedLine,
            addedLine = diff?.addedLine,
        ).takeUnless { it.isEmpty }
    }

    override fun hasSummary(context: ToolUIContext): Boolean {
        if (friendlyExtensionErrorText(context.content) != null) return true
        if (context.tool.isPending) return true
        if (isStreamingIncompleteEditArgs(context)) return false
        val args = context.arguments.jsonObjectOrNull
        val content = context.content?.jsonObjectOrNull
        return !args?.editStrField("id").isNullOrBlank() ||
            !content?.editStrField("id").isNullOrBlank() ||
            !args?.editStrField("relativePath").isNullOrBlank() ||
            !content?.editStrField("relativePath").isNullOrBlank() ||
            (args?.get("edits") as? JsonArray)?.isNotEmpty() == true ||
            args?.containsKey("capabilities") == true ||
            args?.containsKey("permissions") == true
    }

    @Composable
    override fun Summary(context: ToolUIContext) {
        val simulation = rememberExtensionEditSimulation(context)
        val simReport = (simulation as? ExtensionApprovalSimulation.Ready)?.report
        val target = remember(context.arguments, context.content, simReport) {
            cleanCompactTargetName(simReport?.editStrField("name"))
                ?: compactExtensionTarget(context)
        }
        val relativePath = remember(context.arguments, context.content, simReport) {
            extractExtensionEditRelativePath(context, simReport)
        }
        val parsed = remember(
            context.arguments,
            context.content,
            context.loading,
            context.tool.isPending,
            context.tool.isExecuted,
            simReport,
        ) {
            applySimulatedEditMatchOffsets(parseAgentTextEdits(context), simReport)
        }
        val grants = remember(context.arguments, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseExtensionEditGrants(context)
        }
        val isDenied = context.tool.approvalState is ToolApprovalState.Denied
        val error = remember(context.content, isDenied) {
            if (isDenied) null else friendlyExtensionErrorText(context.content)
        }

        val showSimBanner = context.tool.isPending &&
            (simulation is ExtensionApprovalSimulation.Loading || simulation is ExtensionApprovalSimulation.Failed)
        val showGrants = grants != null && grants.hasVisibleContent

        AgentTextEditSummary(
            context = context,
            parsed = parsed,
            errorText = error,
            targetHeader = formatExtensionEditTargetLabel(target, relativePath)?.let { label ->
                {
                    ToolTargetLine(
                        target = label,
                        maxLines = if (context.tool.isPending) Int.MAX_VALUE else 2,
                    )
                }
            },
            metaHeader = {
                AgentTextEditMetaHeader(
                    targetChip = if (context.tool.isPending) {
                        extractCompleteExtensionId(context)?.takeUnless { it == target }
                    } else null,
                    parsed = parsed,
                    inline = true,
                    isPending = context.tool.isPending,
                )
            },
            extraHeader = if (showSimBanner || showGrants) {
                {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (showSimBanner) {
                            ExtensionSimulationBanner(simulation = simulation, compact = true)
                        }
                        if (showGrants) {
                            ExtensionEditGrants(grants = grants)
                        }
                    }
                }
            } else {
                null
            },
        )
    }

    @Composable
    override fun Preview(context: ToolUIContext, onDismissRequest: () -> Unit) {
        val simulation = rememberExtensionEditSimulation(context)
        val simReport = (simulation as? ExtensionApprovalSimulation.Ready)?.report
        val target = remember(context.arguments, context.content, simReport) {
            cleanCompactTargetName(simReport?.editStrField("name"))
                ?: compactExtensionTarget(context)
        }
        val relativePath = remember(context.arguments, context.content, simReport) {
            extractExtensionEditRelativePath(context, simReport)
        }
        val rawId = remember(context.arguments, context.content, context.loading, context.tool.isPending, context.tool.isExecuted) {
            extractCompleteExtensionId(context)
        }
        val parsed = remember(
            context.arguments,
            context.content,
            context.loading,
            context.tool.isPending,
            context.tool.isExecuted,
            simReport,
        ) {
            applySimulatedEditMatchOffsets(parseAgentTextEdits(context), simReport)
        }
        val grants = remember(context.arguments, context.loading, context.tool.isPending, context.tool.isExecuted) {
            parseExtensionEditGrants(context)
        }
        val isDenied = context.tool.approvalState is ToolApprovalState.Denied
        val error = remember(context.content, isDenied) {
            if (isDenied) null else friendlyExtensionErrorText(context.content)
        }

        val showSimBanner = context.tool.isPending &&
            (simulation is ExtensionApprovalSimulation.Loading || simulation is ExtensionApprovalSimulation.Failed)
        val showGrants = grants != null && grants.hasVisibleContent

        AgentTextEditPreview(
            renderer = this,
            context = context,
            parsed = parsed,
            errorText = error,
            metaHeader = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    formatExtensionEditTargetLabel(target, relativePath)?.let { label ->
                        ToolTargetLine(target = label, maxLines = Int.MAX_VALUE)
                    }
                    AgentTextEditMetaHeader(
                        targetChip = rawId?.takeUnless { it == target },
                        parsed = parsed,
                    )
                }
            },
            extraHeader = if (showSimBanner || showGrants) {
                {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        if (showSimBanner) {
                            ExtensionSimulationBanner(simulation = simulation, compact = false)
                        }
                        if (showGrants) {
                            ExtensionEditGrants(grants = grants)
                        }
                    }
                }
            } else {
                null
            },
        )
    }
}

internal fun extractExtensionEditRelativePath(
    context: ToolUIContext,
    simulation: JsonObject? = null,
): String? {
    val fromContent = context.content?.jsonObjectOrNull?.editStrField("relativePath")
        ?.trim()?.takeIf { it.isNotEmpty() }
    if (fromContent != null) return redactFreeTextSecrets(fromContent)
    if (!isStreamingIncompleteEditArgs(context)) {
        val fromArgs = context.arguments.jsonObjectOrNull?.editStrField("relativePath")
            ?.trim()?.takeIf { it.isNotEmpty() }
        if (fromArgs != null) return redactFreeTextSecrets(fromArgs)
    }
    val simOp = (simulation?.get("operations") as? JsonArray)?.firstOrNull()?.jsonObjectOrNull
    val fromSim = simOp?.editStrField("relativePath")?.trim()?.takeIf { it.isNotEmpty() }
    return fromSim?.let(::redactFreeTextSecrets)
}

internal fun applySimulatedEditMatchOffsets(
    parsed: ParsedAgentTextEdits?,
    simulation: JsonObject?,
): ParsedAgentTextEdits? {
    if (parsed == null || simulation == null) return parsed
    val simOp = (simulation["operations"] as? JsonArray)?.firstOrNull()?.jsonObjectOrNull ?: return parsed
    val offsets = simOp["diff"]?.jsonObjectOrNull?.get("matchOffsets") as? JsonArray ?: return parsed
    return parsed.copy(
        edits = parsed.edits.map { hunk ->
            if (hunk.matchOffset != null) hunk else hunk.copy(matchOffset = offsets.getOrNull(hunk.index).agentMatchOffset())
        },
    )
}

private fun formatExtensionEditTargetLabel(
    target: String?,
    relativePath: String?,
): ToolTargetLabel? = when {
    target != null -> ToolTargetLabel(primary = target, secondary = relativePath)
    relativePath != null -> ToolTargetLabel(primary = relativePath, monospacePrimary = true)
    else -> null
}

private data class ExtensionEditPermissionsUpdate(
    val kv: Boolean?,
    val allowedDomains: List<String>?,
    val allowedImageDomains: List<String>?,
    val allowBackgroundHttp: Boolean?,
)

private data class ExtensionEditGrantDeclaration(
    val capabilities: List<String>?,
    val permissions: ExtensionEditPermissionsUpdate?,
) {
    val hasVisibleContent: Boolean
        get() = !capabilities.isNullOrEmpty() ||
            permissions?.kv == true ||
            !permissions?.allowedDomains.isNullOrEmpty() ||
            permissions?.allowedImageDomains != null || permissions?.allowBackgroundHttp != null
}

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
        val allowedDomains = perm.previewExtensionDomains("allowedDomains")
        val imageDomains = perm.previewExtensionDomains("allowedImageDomains")
        val backgroundHttp = perm["allowBackgroundHttp"]?.jsonPrimitiveOrNull?.booleanOrNull
        if (kv != null || allowedDomains != null || imageDomains != null || backgroundHttp != null) {
            ExtensionEditPermissionsUpdate(kv, allowedDomains, imageDomains, backgroundHttp)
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
            ExtensionImageAndBackgroundGrants(permissions.allowedImageDomains, permissions.allowBackgroundHttp)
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
