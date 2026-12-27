package me.rerere.rikkahub.ui.pages.setting

import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingToolbarDefaults.ScreenOffset
import androidx.compose.material3.FloatingToolbarDefaults.floatingToolbarVerticalNestedScroll
import androidx.compose.material3.HorizontalFloatingToolbar
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.ai.core.InputSchema
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowUp01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.FloppyDisk
import me.rerere.hugeicons.stroke.Settings03
import me.rerere.hugeicons.stroke.Tools
import me.rerere.hugeicons.stroke.View
import me.rerere.hugeicons.stroke.ViewOff
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.ai.mcp.McpManager
import me.rerere.rikkahub.data.ai.mcp.McpServerConfig
import me.rerere.rikkahub.data.ai.mcp.McpTool
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceLabel
import me.rerere.rikkahub.ui.components.ui.PagerTab
import me.rerere.rikkahub.ui.components.ui.PagerTabs
import me.rerere.rikkahub.ui.components.ui.Tag
import me.rerere.rikkahub.ui.components.ui.TagType
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.ui.components.RikkaConfirmDialog
import me.rerere.ui.toast.ToastType
import org.koin.androidx.compose.koinViewModel
import org.koin.compose.koinInject
import kotlin.uuid.Uuid

private enum class McpDetailTab(
    override val icon: ImageVector,
    @param:StringRes private val labelRes: Int,
) : PagerTab {
    BASIC(HugeIcons.Settings03, R.string.setting_mcp_page_basic_settings),
    TOOLS(HugeIcons.Tools, R.string.setting_mcp_page_tools);

    override val label: String
        @Composable get() = stringResource(labelRes)
}

@Composable
fun SettingMcpDetailPage(id: Uuid, vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val navController = LocalNavController.current
    val config = settings.mcpServers.find { it.id == id } ?: return
    val pager = rememberPagerState { McpDetailTab.entries.size }
    val toaster = LocalToaster.current
    val context = LocalContext.current
    // 草稿放在页面这一层，切到工具页再切回来不会丢掉没保存的修改
    var draft by remember { mutableStateOf(config) }

    val onSave = {
        // 只合并基础设置里能改的字段，工具列表和 OAuth 状态以后台同步写回的为准
        vm.updateSettings { latest ->
            latest.copy(
                mcpServers = latest.mcpServers.map { server ->
                    if (server.id == id) {
                        draft.clone(
                            commonOptions = server.commonOptions.copy(
                                enable = draft.commonOptions.enable,
                                name = draft.commonOptions.name,
                                headers = draft.commonOptions.headers,
                                forwardInstructions = draft.commonOptions.forwardInstructions,
                            )
                        )
                    } else {
                        server
                    }
                }
            )
        }
        toaster.show(
            context.getString(R.string.setting_provider_page_save_success),
            type = ToastType.Success
        )
    }
    val onDelete = {
        vm.updateSettings { latest ->
            latest.copy(mcpServers = latest.mcpServers.filter { it.id != id })
        }
        navController.popBackStack()
    }
    val onToolChange = { tool: McpTool ->
        vm.updateSettings { latest ->
            latest.copy(
                mcpServers = latest.mcpServers.map { server ->
                    if (server.id == id) {
                        server.clone(
                            commonOptions = server.commonOptions.copy(
                                tools = server.commonOptions.tools.map {
                                    if (it.name == tool.name) {
                                        it.copy(enable = tool.enable, needsApproval = tool.needsApproval)
                                    } else {
                                        it
                                    }
                                }
                            )
                        )
                    } else {
                        server
                    }
                }
            )
        }
    }

    Scaffold(
        containerColor = CustomColors.topBarColors.containerColor,
        topBar = {
            TopAppBar(
                navigationIcon = {
                    BackButton()
                },
                colors = CustomColors.topBarColors,
                title = {
                    Text(
                        text = config.commonOptions.name.ifBlank { "MCP" },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                },
            )
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(it)
                .consumeWindowInsets(it)
        ) {
            PagerTabs(
                pagerState = pager,
                tabs = McpDetailTab.entries,
                modifier = Modifier.padding(vertical = 4.dp),
                contentPadding = PaddingValues(horizontal = 16.dp),
            )

            HorizontalPager(
                state = pager,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
            ) { page ->
                when (McpDetailTab.entries[page]) {
                    McpDetailTab.BASIC -> {
                        McpBasicSettingsTab(
                            draft = draft,
                            onEdit = { draft = it },
                            onSave = onSave,
                            onDelete = onDelete,
                        )
                    }

                    McpDetailTab.TOOLS -> {
                        McpToolsConfigure(
                            config = config,
                            onToolChange = onToolChange,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun McpBasicSettingsTab(
    draft: McpServerConfig,
    onEdit: (McpServerConfig) -> Unit,
    onSave: () -> Unit,
    onDelete: () -> Unit,
) {
    var showDeleteDialog by remember { mutableStateOf(false) }
    var expanded by rememberSaveable { mutableStateOf(true) }
    val canSave = draft.commonOptions.name.isNotBlank() && isValidMcpName(draft.commonOptions.name)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .imePadding()
    ) {
        McpCommonOptionsConfigure(
            config = draft,
            update = onEdit,
            modifier = Modifier.floatingToolbarVerticalNestedScroll(
                expanded = expanded,
                onExpand = { expanded = true },
                onCollapse = { expanded = false },
            ),
        )

        // 键盘弹出时收起，不然会盖住正在输入的那一行
        AnimatedVisibility(
            visible = !WindowInsets.isImeVisible,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .offset(y = -ScreenOffset),
            enter = fadeIn() + scaleIn(initialScale = 0.8f),
            exit = fadeOut() + scaleOut(targetScale = 0.8f),
        ) {
            HorizontalFloatingToolbar(
                expanded = expanded,
                colors = CustomColors.floatingToolbarColors,
                leadingContent = {
                    IconButton(
                        onClick = {
                            showDeleteDialog = true
                        },
                    ) {
                        Icon(HugeIcons.Delete01, stringResource(R.string.delete))
                    }
                },
            ) {
                Button(
                    onClick = onSave,
                    enabled = canSave,
                ) {
                    Row(
                        horizontalArrangement = Arrangement.Center,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            HugeIcons.FloppyDisk,
                            contentDescription = stringResource(R.string.setting_mcp_page_save)
                        )
                        AnimatedVisibility(expanded) {
                            Row {
                                Spacer(modifier = Modifier.size(8.dp))
                                Text(stringResource(R.string.setting_mcp_page_save))
                            }
                        }
                    }
                }
            }
        }
    }

    RikkaConfirmDialog(
        show = showDeleteDialog,
        title = stringResource(R.string.confirm_delete),
        confirmText = stringResource(R.string.delete),
        dismissText = stringResource(R.string.cancel),
        onConfirm = {
            showDeleteDialog = false
            onDelete()
        },
        onDismiss = { showDeleteDialog = false },
        destructive = true,
    ) {
        Text(stringResource(R.string.common_delete_confirm_message, draft.commonOptions.name))
    }
}

@Composable
private fun McpCommonOptionsConfigure(
    config: McpServerConfig,
    update: (McpServerConfig) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            // 底部留出悬浮工具栏的位置
            .padding(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 128.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        CardGroup {
            switchItem(
                checked = config.commonOptions.enable,
                onCheckedChange = { enabled ->
                    update(config.clone(commonOptions = config.commonOptions.copy(enable = enabled)))
                },
                headlineContent = { Text(stringResource(R.string.setting_mcp_page_enable)) },
                supportingContent = { Text(stringResource(R.string.setting_mcp_page_enable_desc)) },
            )
            switchItem(
                checked = config.commonOptions.forwardInstructions,
                onCheckedChange = { forward ->
                    update(config.clone(commonOptions = config.commonOptions.copy(forwardInstructions = forward)))
                },
                headlineContent = { Text(stringResource(R.string.setting_mcp_page_forward_instructions)) },
                supportingContent = { Text(stringResource(R.string.setting_mcp_page_forward_instructions_desc)) },
            )
        }

        CardGroup {
            // 名称输入框
            formItem(
                headlineContent = { Text(stringResource(R.string.setting_mcp_page_name)) },
                supportingContent = { Text(stringResource(R.string.setting_mcp_page_name_desc)) },
            ) {
                val nameInvalid = !isValidMcpName(config.commonOptions.name)
                OutlinedTextField(
                    shape = MaterialTheme.shapes.medium,
                    value = config.commonOptions.name,
                    onValueChange = { name ->
                        update(config.clone(commonOptions = config.commonOptions.copy(name = name)))
                    },
                    label = { Text(stringResource(R.string.setting_mcp_page_name)) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = { Text(stringResource(R.string.setting_mcp_page_name_placeholder)) },
                    isError = nameInvalid,
                    supportingText = if (nameInvalid) {
                        { Text(stringResource(R.string.setting_mcp_page_name_invalid)) }
                    } else null
                )
            }

            // 传输类型选择
            formItem(
                headlineContent = { Text(stringResource(R.string.setting_mcp_page_transport_type)) },
                supportingContent = { Text(stringResource(R.string.setting_mcp_page_transport_type_desc)) },
            ) {
                val transportTypes = listOf(
                    "Streamable HTTP",
                    "SSE"
                )
                val currentTypeIndex = when (config) {
                    is McpServerConfig.StreamableHTTPServer -> 0
                    is McpServerConfig.SseTransportServer -> 1
                }

                ConnectedChoiceButtons(
                    options = transportTypes.indices.toList(),
                    selected = currentTypeIndex,
                    onSelect = { index ->
                        val currentUrl = when (config) {
                            is McpServerConfig.SseTransportServer -> config.url
                            is McpServerConfig.StreamableHTTPServer -> config.url
                        }
                        val newConfig = when (index) {
                            0 -> McpServerConfig.StreamableHTTPServer(
                                id = config.id,
                                commonOptions = config.commonOptions,
                                url = currentUrl,
                            )

                            1 -> McpServerConfig.SseTransportServer(
                                id = config.id,
                                commonOptions = config.commonOptions,
                                url = currentUrl,
                            )

                            else -> config
                        }
                        update(newConfig)
                    },
                ) { index, selected ->
                    ConnectedChoiceLabel(
                        text = transportTypes[index],
                        selected = selected,
                    )
                }
            }

            // 服务器地址配置
            formItem(
                headlineContent = { Text(stringResource(R.string.setting_mcp_page_server_url)) },
                supportingContent = {
                    Text(
                        when (config) {
                            is McpServerConfig.SseTransportServer -> stringResource(R.string.setting_mcp_page_sse_url_desc)
                            is McpServerConfig.StreamableHTTPServer -> stringResource(R.string.setting_mcp_page_streamable_http_url_desc)
                        }
                    )
                },
            ) {
                OutlinedTextField(
                    shape = MaterialTheme.shapes.medium,
                    value = when (config) {
                        is McpServerConfig.SseTransportServer -> config.url
                        is McpServerConfig.StreamableHTTPServer -> config.url
                    },
                    onValueChange = { url ->
                        update(
                            when (config) {
                                is McpServerConfig.SseTransportServer -> config.copy(url = url)
                                is McpServerConfig.StreamableHTTPServer -> config.copy(url = url)
                            }
                        )
                    },
                    label = { Text(stringResource(R.string.setting_mcp_page_url_label)) },
                    modifier = Modifier.fillMaxWidth(),
                    placeholder = {
                        Text(
                            when (config) {
                                is McpServerConfig.SseTransportServer -> stringResource(R.string.setting_mcp_page_sse_url_placeholder)
                                is McpServerConfig.StreamableHTTPServer -> stringResource(R.string.setting_mcp_page_streamable_http_url_placeholder)
                            }
                        )
                    }
                )
            }
        }

        CardGroup {
            // 请求头配置
            formItem(
                headlineContent = { Text(stringResource(R.string.setting_mcp_page_custom_headers)) },
                supportingContent = { Text(stringResource(R.string.setting_mcp_page_custom_headers_desc)) },
            ) {
                Column(
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    config.commonOptions.headers.forEachIndexed { index, header ->
                        var headerName by remember(header.first) { mutableStateOf(header.first) }
                        var headerValue by remember(header.second) { mutableStateOf(header.second) }
                        var headerValueVisible by rememberSaveable { mutableStateOf(false) }

                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                OutlinedTextField(
                                    shape = MaterialTheme.shapes.medium,
                                    value = headerName,
                                    onValueChange = {
                                        headerName = it
                                        val updatedHeaders =
                                            config.commonOptions.headers.toMutableList()
                                        updatedHeaders[index] =
                                            it.trim() to updatedHeaders[index].second
                                        update(config.clone(commonOptions = config.commonOptions.copy(headers = updatedHeaders)))
                                    },
                                    label = { Text(stringResource(R.string.setting_mcp_page_header_name)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    placeholder = { Text(stringResource(R.string.setting_mcp_page_header_name_placeholder)) }
                                )
                                Spacer(Modifier.height(8.dp))
                                OutlinedTextField(
                                    shape = MaterialTheme.shapes.medium,
                                    value = headerValue,
                                    onValueChange = {
                                        headerValue = it
                                        val updatedHeaders =
                                            config.commonOptions.headers.toMutableList()
                                        updatedHeaders[index] = updatedHeaders[index].first to it.trim()
                                        update(config.clone(commonOptions = config.commonOptions.copy(headers = updatedHeaders)))
                                    },
                                    label = { Text(stringResource(R.string.setting_mcp_page_header_value)) },
                                    modifier = Modifier.fillMaxWidth(),
                                    visualTransformation = if (headerValueVisible) VisualTransformation.None else PasswordVisualTransformation(),
                                    trailingIcon = {
                                        IconButton(onClick = { headerValueVisible = !headerValueVisible }) {
                                            Icon(
                                                if (headerValueVisible) HugeIcons.ViewOff else HugeIcons.View,
                                                contentDescription = null
                                            )
                                        }
                                    },
                                    placeholder = { Text(stringResource(R.string.setting_mcp_page_header_value_placeholder)) }
                                )
                            }
                            IconButton(onClick = {
                                val updatedHeaders = config.commonOptions.headers.toMutableList()
                                updatedHeaders.removeAt(index)
                                update(config.clone(commonOptions = config.commonOptions.copy(headers = updatedHeaders)))
                            }) {
                                Icon(
                                    HugeIcons.Delete01,
                                    contentDescription = stringResource(R.string.setting_mcp_page_delete_header)
                                )
                            }
                        }
                    }

                    FilledTonalButton(
                        onClick = {
                            val updatedHeaders = config.commonOptions.headers.toMutableList()
                            updatedHeaders.add("" to "")
                            update(config.clone(commonOptions = config.commonOptions.copy(headers = updatedHeaders)))
                        },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Icon(
                            HugeIcons.Add01,
                            contentDescription = stringResource(R.string.setting_mcp_page_add_header)
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(R.string.setting_mcp_page_add_header))
                    }
                }
            }
        }
    }
}

@Composable
private fun McpToolsConfigure(
    config: McpServerConfig,
    onToolChange: (McpTool) -> Unit,
) {
    val mcpManager = koinInject<McpManager>()
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (mcpManager.getClient(config) == null) {
            item {
                Text(stringResource(R.string.setting_mcp_page_tools_unavailable_message))
            }
        }
        items(config.commonOptions.tools) { tool ->
            McpToolCard(
                tool = tool,
                onEnableChange = { onToolChange(tool.copy(enable = it)) },
                onNeedsApprovalChange = { onToolChange(tool.copy(needsApproval = it)) },
            )
        }
    }
}

@Composable
private fun McpToolCard(
    tool: McpTool,
    onEnableChange: (Boolean) -> Unit,
    onNeedsApprovalChange: (Boolean) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val schema = (tool.inputSchema as? InputSchema.Obj)?.takeIf { it.properties.isNotEmpty() }
    val description = tool.description?.takeIf { it.isNotBlank() }
    val hasDetails = description != null || schema != null

    Card(
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = CustomColors.listItemColors.containerColor
        ),
    ) {
        Column(
            modifier = Modifier
                .animateContentSize()
                .fillMaxWidth(),
        ) {
            // 标题行：工具名称与展开/收起
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (hasDetails) Modifier.clickable { expanded = !expanded } else Modifier)
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = tool.name,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (hasDetails) {
                    Icon(
                        imageVector = if (expanded) HugeIcons.ArrowUp01 else HugeIcons.ArrowDown01,
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            // 展开后显示描述和参数
            if (expanded && hasDetails) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 16.dp, end = 16.dp, bottom = 8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (description != null) {
                        Text(
                            text = description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                        )
                    }
                    if (schema != null) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            schema.properties.forEach { (key, _) ->
                                Tag(
                                    type = if (schema.required?.contains(key) == true) TagType.INFO else TagType.DEFAULT
                                ) {
                                    Text(
                                        text = key,
                                        style = MaterialTheme.typography.bodySmall,
                                    )
                                }
                            }
                        }
                    }
                }
            }
            // 启用开关（整行可点）
            McpToolSwitchRow(
                label = stringResource(R.string.setting_mcp_page_enable),
                checked = tool.enable,
                onCheckedChange = onEnableChange,
            )
            // 需要审批开关（整行可点）
            McpToolSwitchRow(
                label = stringResource(R.string.setting_mcp_page_needs_approval),
                checked = tool.needsApproval,
                onCheckedChange = onNeedsApprovalChange,
            )
        }
    }
}

@Composable
private fun McpToolSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(
                value = checked,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 16.dp, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.weight(1f),
        )
        Switch(
            checked = checked,
            onCheckedChange = null,
        )
    }
}

private fun isValidMcpName(name: String): Boolean {
    return name.isEmpty() || name.all { it in 'a'..'z' || it in 'A'..'Z' || it in '0'..'9' }
}
