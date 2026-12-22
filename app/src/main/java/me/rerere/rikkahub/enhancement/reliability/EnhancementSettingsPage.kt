package me.rerere.rikkahub.enhancement.reliability

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.ai.provider.ModelType
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiBrain01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.Cancel01
import me.rerere.hugeicons.stroke.DashboardSpeed02
import me.rerere.hugeicons.stroke.Layers01
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.ScanText
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.EnhancementSetting
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.ui.components.ai.ModelListSheet
import me.rerere.rikkahub.ui.components.ai.rememberModelListState
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.CardGroupIcon
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.utils.plus
import org.koin.compose.koinInject

@Composable
fun EnhancementSettingsPage() {
    val settingsStore: SettingsStore = koinInject()
    val settings by settingsStore.settingsFlow.collectAsStateWithLifecycle()
    val enhancement = settings.enhancementSetting
    val scope = rememberCoroutineScope()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()
    val fallbackModels = rememberModelListState(
        modelId = enhancement.fallbackModelId,
        providers = settings.providers.filter { it.enabled },
        type = ModelType.CHAT,
    )

    fun updateEnhancement(transform: (EnhancementSetting) -> EnhancementSetting) {
        scope.launch {
            settingsStore.update { latest ->
                latest.copy(enhancementSetting = transform(latest.enhancementSetting))
            }
        }
    }

    ModelListSheet(state = fallbackModels) { model ->
        updateEnhancement { it.copy(fallbackModelId = model.id) }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.ex_reliability_title)) },
                navigationIcon = { BackButton() },
                scrollBehavior = scrollBehavior,
                colors = CustomColors.topBarColors,
            )
        },
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        containerColor = CustomColors.topBarColors.containerColor,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = innerPadding + PaddingValues(
                start = 16.dp,
                end = 16.dp,
                top = 8.dp,
                bottom = 24.dp,
            ),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "context_savings") {
                CardGroup(title = { Text(stringResource(R.string.ex_reliability_context_search)) }) {
                    switchItem(
                        checked = enhancement.enableToolResultTruncation,
                        onCheckedChange = { enabled ->
                            updateEnhancement { it.copy(enableToolResultTruncation = enabled) }
                        },
                        leadingContent = {
                            EnhancementSwitchIcon(
                                icon = HugeIcons.ScanText,
                                enabled = enhancement.enableToolResultTruncation,
                                activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_reliability_truncate_results)) },
                        supportingContent = { Text(stringResource(R.string.ex_reliability_truncate_results_description)) },
                    )
                    switchItem(
                        checked = enhancement.enableTransientContextPruning,
                        onCheckedChange = { enabled ->
                            updateEnhancement { it.copy(enableTransientContextPruning = enabled) }
                        },
                        leadingContent = {
                            EnhancementSwitchIcon(
                                icon = HugeIcons.Layers01,
                                enabled = enhancement.enableTransientContextPruning,
                                activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_reliability_fold_history)) },
                        supportingContent = { Text(stringResource(R.string.ex_reliability_fold_history_description)) },
                    )
                    switchItem(
                        checked = enhancement.enablePrefixStabilization,
                        onCheckedChange = { enabled ->
                            updateEnhancement { it.copy(enablePrefixStabilization = enabled) }
                        },
                        leadingContent = {
                            EnhancementSwitchIcon(
                                icon = HugeIcons.Pin,
                                enabled = enhancement.enablePrefixStabilization,
                                activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_reliability_stable_prefix)) },
                        supportingContent = { Text(stringResource(R.string.ex_reliability_stable_prefix_description)) },
                    )
                    switchItem(
                        checked = enhancement.enableMemoryPreRecall,
                        onCheckedChange = { enabled ->
                            updateEnhancement { it.copy(enableMemoryPreRecall = enabled) }
                        },
                        leadingContent = {
                            EnhancementSwitchIcon(
                                icon = HugeIcons.Brain02,
                                enabled = enhancement.enableMemoryPreRecall,
                                activeContainerColor = MaterialTheme.colorScheme.primaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_reliability_memory_recall)) },
                        supportingContent = { Text(stringResource(R.string.ex_reliability_memory_recall_description)) },
                    )
                }
            }

            item(key = "relay_compatibility") {
                CardGroup(title = { Text(stringResource(R.string.ex_reliability_proxy_compatibility)) }) {
                    item(
                        onClick = fallbackModels::open,
                        headlineContent = { Text(stringResource(R.string.ex_reliability_fallback_model)) },
                        overlineContent = {
                            Text(fallbackModels.currentModel?.displayName ?: stringResource(R.string.ex_card_off))
                        },
                        supportingContent = { Text(stringResource(R.string.ex_reliability_fallback_description)) },
                        trailingContent = {
                            if (enhancement.fallbackModelId != null) {
                                IconButton(onClick = { updateEnhancement { it.copy(fallbackModelId = null) } }) {
                                    Icon(HugeIcons.Cancel01, contentDescription = stringResource(R.string.clear))
                                }
                            }
                        },
                    )
                    switchItem(
                        checked = enhancement.enableAntiEmptyResponse,
                        onCheckedChange = { enabled ->
                            updateEnhancement { it.copy(enableAntiEmptyResponse = enabled) }
                        },
                        leadingContent = {
                            EnhancementSwitchIcon(
                                icon = HugeIcons.Refresh01,
                                enabled = enhancement.enableAntiEmptyResponse,
                                activeContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_reliability_retry_empty)) },
                        supportingContent = { Text(stringResource(R.string.ex_reliability_retry_empty_description)) },
                    )
                    switchItem(
                        checked = enhancement.enableProxyReplyFix,
                        onCheckedChange = { enabled ->
                            updateEnhancement { it.copy(enableProxyReplyFix = enabled) }
                        },
                        leadingContent = {
                            EnhancementSwitchIcon(
                                icon = HugeIcons.AiBrain01,
                                enabled = enhancement.enableProxyReplyFix,
                                activeContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_reliability_recover_reasoning)) },
                        supportingContent = { Text(stringResource(R.string.ex_reliability_recover_reasoning_description)) },
                    )
                    switchItem(
                        checked = enhancement.enableSystemPromptInChat,
                        onCheckedChange = { enabled ->
                            updateEnhancement { it.copy(enableSystemPromptInChat = enabled) }
                        },
                        leadingContent = {
                            EnhancementSwitchIcon(
                                icon = HugeIcons.BubbleChat,
                                enabled = enhancement.enableSystemPromptInChat,
                                activeContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_reliability_system_to_conversation)) },
                        supportingContent = { Text(stringResource(R.string.ex_reliability_system_to_conversation_description)) },
                    )
                }
            }

            item(key = "diagnostics") {
                CardGroup(title = { Text(stringResource(R.string.ex_reliability_diagnostics)) }) {
                    switchItem(
                        checked = enhancement.enablePromptCacheDiagnostics,
                        onCheckedChange = { enabled ->
                            updateEnhancement { it.copy(enablePromptCacheDiagnostics = enabled) }
                            if (!enabled) PromptDebugCache.clear()
                        },
                        leadingContent = {
                            EnhancementSwitchIcon(
                                icon = HugeIcons.DashboardSpeed02,
                                enabled = enhancement.enablePromptCacheDiagnostics,
                                activeContainerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                activeContentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            )
                        },
                        headlineContent = { Text(stringResource(R.string.ex_reliability_prompt_cache)) },
                        supportingContent = { Text(stringResource(R.string.ex_reliability_prompt_cache_description)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun EnhancementSwitchIcon(
    icon: ImageVector,
    enabled: Boolean,
    activeContainerColor: Color,
    activeContentColor: Color,
) {
    CardGroupIcon(
        icon = icon,
        containerColor = if (enabled) activeContainerColor else MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = if (enabled) activeContentColor else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
