package me.rerere.rikkahub.enhancement.reliability

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.AiBrain01
import me.rerere.hugeicons.stroke.Brain02
import me.rerere.hugeicons.stroke.BubbleChat
import me.rerere.hugeicons.stroke.DashboardSpeed02
import me.rerere.hugeicons.stroke.Layers01
import me.rerere.hugeicons.stroke.Pin
import me.rerere.hugeicons.stroke.Refresh01
import me.rerere.hugeicons.stroke.ScanText
import me.rerere.rikkahub.data.datastore.EnhancementSetting
import me.rerere.rikkahub.data.datastore.SettingsStore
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

    fun updateEnhancement(transform: (EnhancementSetting) -> EnhancementSetting) {
        scope.launch {
            settingsStore.update { latest ->
                latest.copy(enhancementSetting = transform(latest.enhancementSetting))
            }
        }
    }

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text("增强与优化") },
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
                CardGroup(title = { Text("上下文与搜索省流") }) {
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
                        headlineContent = { Text("工具与网页结果截断") },
                        supportingContent = { Text("超长工具与抓取结果保留头尾 20K") },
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
                        headlineContent = { Text("历史媒体与搜索折叠") },
                        supportingContent = { Text("折叠旧轮大附件，AI 可按需回查") },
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
                        headlineContent = { Text("提示词前缀稳定") },
                        supportingContent = { Text("将动态注入后移并冻结日期，提升缓存命中") },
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
                        headlineContent = { Text("本地记忆预召回") },
                        supportingContent = { Text("按关键词预注入相关记忆，减少额外调用") },
                    )
                }
            }

            item(key = "relay_compatibility") {
                CardGroup(title = { Text("中转兼容与防空回复") }) {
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
                        headlineContent = { Text("防空回复自动重试") },
                        supportingContent = { Text("空回复时微扰末轮自动重试") },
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
                        headlineContent = { Text("思考误当正文修复") },
                        supportingContent = { Text("无正文时将思考内容提升为回复") },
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
                        headlineContent = { Text("System 转对话流") },
                        supportingContent = { Text("兼容拒收系统提示词的中转接口") },
                    )
                }
            }

            item(key = "diagnostics") {
                CardGroup(title = { Text("调试与诊断") }) {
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
                        headlineContent = { Text("提示词缓存诊断") },
                        supportingContent = { Text("在聊天菜单查看前缀命中与分叉位置") },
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
