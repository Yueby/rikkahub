package me.rerere.rikkahub.enhancement.highlight

import androidx.compose.ui.res.stringResource
import me.rerere.rikkahub.R
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LargeFlexibleTopAppBar
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Add01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Refresh03
import me.rerere.rikkahub.ui.components.nav.BackButton
import me.rerere.rikkahub.ui.components.richtext.MaterialMarkdown
import me.rerere.rikkahub.ui.components.ui.CardGroup
import me.rerere.rikkahub.ui.components.ui.ConnectedChoiceButtons
import me.rerere.rikkahub.ui.components.ui.switchItem
import me.rerere.rikkahub.ui.pages.setting.SettingVM
import me.rerere.rikkahub.ui.theme.CustomColors
import me.rerere.rikkahub.ui.theme.LocalDarkMode
import me.rerere.rikkahub.utils.plus
import org.koin.androidx.compose.koinViewModel
import kotlin.uuid.Uuid

@Composable
private fun TextHighlightRule.localizedName(): String =
    builtinNameRes?.let { stringResource(it) } ?: name

private enum class PreviewAppearance(val labelRes: Int) {
    CURRENT(R.string.ex_highlight_current),
    LIGHT(R.string.ex_highlight_light),
    DARK(R.string.ex_highlight_dark),
}

private enum class HighlightScopeMode(val labelRes: Int) {
    ALL(R.string.ex_highlight_all_assistants),
    SELECTED(R.string.ex_highlight_selected_assistants),
}

private val QUICK_SYMBOL_TOKENS = listOf("“”", "「」", "【】", "（）", "()", "《》", "〔〕", "『』", "\"\"", "<<|>>")

private val LIGHT_SWATCHES = listOf(
    "#9A5D10",
    "#A83B74",
    "#1D6FA5",
    "#4965B5",
    "#267B5A",
    "#B8423A",
    "#7C49B8",
    "#0E7C7B",
)

private val DARK_SWATCHES = listOf(
    "#EFC06E",
    "#F08CC0",
    "#74BEEF",
    "#9BB4FF",
    "#6FD6A8",
    "#FF8A80",
    "#C89BFF",
    "#64DFDF",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TextHighlightSettingsPage(vm: SettingVM = koinViewModel()) {
    val settings by vm.settings.collectAsStateWithLifecycle()
    val config = settings.displaySetting.textHighlightConfig
    val assistants = settings.assistants
    val isAppDark = LocalDarkMode.current
    var previewMode by remember { mutableStateOf(PreviewAppearance.CURRENT) }
    var editingRule by remember { mutableStateOf<TextHighlightRule?>(null) }
    var creatingRule by remember { mutableStateOf(false) }
    var showResetConfirm by remember { mutableStateOf(false) }
    var scopeMode by remember(config.assistantIds.isEmpty()) {
        mutableStateOf(if (config.assistantIds.isEmpty()) HighlightScopeMode.ALL else HighlightScopeMode.SELECTED)
    }

    fun updateConfig(next: TextHighlightConfig) {
        vm.updateSettings { current ->
            current.copy(
                displaySetting = current.displaySetting.copy(textHighlightConfig = next),
            )
        }
    }

    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        topBar = {
            LargeFlexibleTopAppBar(
                title = { Text(stringResource(R.string.ex_highlight_title)) },
                navigationIcon = { BackButton() },
                actions = {
                    IconButton(onClick = { showResetConfirm = true }) {
                        Icon(HugeIcons.Refresh03, contentDescription = stringResource(R.string.ex_highlight_reset_rules))
                    }
                },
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
            item {
                CardGroup {
                    switchItem(
                        checked = config.enabled,
                        onCheckedChange = { updateConfig(config.copy(enabled = it)) },
                        headlineContent = { Text(stringResource(R.string.ex_highlight_enable)) },
                        supportingContent = {
                            Text(stringResource(R.string.ex_highlight_description))
                        },
                    )
                    if (config.enabled && assistants.isNotEmpty()) {
                        formItem(
                            headlineContent = { Text(stringResource(R.string.ex_highlight_scope)) },
                            supportingContent = {
                                Text(
                                    if (scopeMode == HighlightScopeMode.ALL) {
                                        stringResource(R.string.ex_highlight_scope_all)
                                    } else {
                                        stringResource(R.string.ex_highlight_scope_selected)
                                    },
                                )
                            },
                        ) {
                            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                ConnectedChoiceButtons(
                                    options = HighlightScopeMode.entries,
                                    selected = scopeMode,
                                    onSelect = { mode ->
                                        scopeMode = mode
                                        if (mode == HighlightScopeMode.ALL) {
                                            updateConfig(config.copy(assistantIds = emptySet()))
                                        } else if (config.assistantIds.isEmpty()) {
                                            val defaultId = settings.assistantId.toString()
                                            val initialId = assistants.firstOrNull { it.id.toString() == defaultId }
                                                ?.id?.toString()
                                                ?: assistants.first().id.toString()
                                            updateConfig(config.copy(assistantIds = setOf(initialId)))
                                        }
                                    },
                                ) { mode, _ ->
                                    Text(stringResource(mode.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis)
                                }
                                if (scopeMode == HighlightScopeMode.SELECTED) {
                                    FlowRow(
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp),
                                    ) {
                                        assistants.forEach { assistant ->
                                            val id = assistant.id.toString()
                                            val selected = id in config.assistantIds
                                            FilterChip(
                                                selected = selected,
                                                onClick = {
                                                    val nextIds = if (selected) {
                                                        config.assistantIds - id
                                                    } else {
                                                        config.assistantIds + id
                                                    }
                                                    updateConfig(config.copy(assistantIds = nextIds))
                                                },
                                                label = {
                                                    Text(
                                                        text = assistant.name.ifBlank { stringResource(R.string.ex_highlight_unnamed_assistant) },
                                                        maxLines = 1,
                                                        overflow = TextOverflow.Ellipsis,
                                                    )
                                                },
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item {
                val previewDark = when (previewMode) {
                    PreviewAppearance.CURRENT -> isAppDark
                    PreviewAppearance.LIGHT -> false
                    PreviewAppearance.DARK -> true
                }
                val previewBg = if (previewDark) Color(0xFF1A1B1E) else Color(0xFFF7F7FA)
                val previewText = if (previewDark) Color(0xFFE6E6EC) else Color(0xFF1C1C22)
                val previewSample = stringResource(R.string.ex_highlight_preview_sample)
                val highlightedPreview = remember(config, previewDark, previewSample) {
                    MarkdownTextHighlighter.highlight(
                        content = previewSample,
                        config = config.copy(enabled = true),
                        dark = previewDark,
                        streaming = false,
                    )
                }
                CardGroup(title = { Text(stringResource(R.string.ex_highlight_live_preview)) }) {
                    formItem {
                        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            ConnectedChoiceButtons(
                                options = PreviewAppearance.entries,
                                selected = previewMode,
                                onSelect = { previewMode = it },
                            ) { mode, _ ->
                                Text(stringResource(mode.labelRes), maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Surface(
                                modifier = Modifier.fillMaxWidth(),
                                shape = RoundedCornerShape(16.dp),
                                color = previewBg,
                                contentColor = previewText,
                            ) {
                                MaterialMarkdown(
                                    content = highlightedPreview,
                                    modifier = Modifier.padding(14.dp),
                                    style = MaterialTheme.typography.bodyMedium.copy(color = previewText),
                                )
                            }
                        }
                    }
                }
            }

            item {
                CardGroup(title = { Text(stringResource(R.string.ex_highlight_rule_count, config.rules.size)) }) {
                    config.rules.forEach { rule ->
                        val activeColor = Color(parseHexColorArgb(rule.activeColorHex(isAppDark), 0xFF9A5D10))
                        val lightColor = Color(parseHexColorArgb(rule.lightColorHex, 0xFF9A5D10))
                        val darkColor = Color(parseHexColorArgb(rule.darkColorHex, 0xFFEFC06E))
                        item(
                            onClick = { editingRule = rule },
                            leadingContent = {
                                DualColorDot(
                                    primary = activeColor,
                                    lightColor = lightColor,
                                    darkColor = darkColor,
                                )
                            },
                            headlineContent = {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Text(
                                        text = rule.localizedName(),
                                        style = MaterialTheme.typography.titleSmallEmphasized,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    Surface(
                                        shape = CircleShape,
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    ) {
                                        Text(
                                            text = formatSymbolPairs(rule.pairs),
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            },
                            supportingContent = {
                                val styleLabel = listOfNotNull(
                                    if (rule.bold) stringResource(R.string.ex_highlight_bold) else null,
                                    if (rule.italic) stringResource(R.string.ex_highlight_italic) else null,
                                    if (!rule.includeSymbols) stringResource(R.string.ex_highlight_exclude_punctuation) else null,
                                ).joinToString(" · ")
                                val colors = stringResource(
                                    R.string.ex_highlight_colors,
                                    rule.lightColorHex,
                                    rule.darkColorHex,
                                )
                                Text(
                                    text = buildString {
                                        append(colors)
                                        if (styleLabel.isNotEmpty()) append("  ·  $styleLabel")
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            trailingContent = {
                                Switch(
                                    checked = rule.enabled,
                                    onCheckedChange = { checked ->
                                        updateConfig(
                                            config.copy(
                                                rules = config.rules.map {
                                                    if (it.id == rule.id) it.copy(enabled = checked) else it
                                                },
                                            ),
                                        )
                                    },
                                )
                            },
                        )
                    }
                }
            }

            item {
                FilledTonalButton(
                    onClick = { creatingRule = true },
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    contentPadding = PaddingValues(vertical = 14.dp),
                ) {
                    Icon(HugeIcons.Add01, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(R.string.ex_highlight_add_custom_rule))
                }
            }
        }
    }

    val sheetRule = editingRule
    if (sheetRule != null || creatingRule) {
        TextHighlightRuleSheet(
            initial = sheetRule,
            onDismiss = {
                editingRule = null
                creatingRule = false
            },
            onSave = { saved ->
                val nextRules = if (sheetRule == null) {
                    config.rules + saved
                } else {
                    config.rules.map { if (it.id == saved.id) saved else it }
                }
                updateConfig(config.copy(rules = nextRules))
                editingRule = null
                creatingRule = false
            },
            onDelete = if (sheetRule != null) {
                {
                    updateConfig(config.copy(rules = config.rules.filterNot { it.id == sheetRule.id }))
                    editingRule = null
                }
            } else {
                null
            },
        )
    }

    if (showResetConfirm) {
        AlertDialog(
            onDismissRequest = { showResetConfirm = false },
            title = { Text(stringResource(R.string.ex_highlight_reset_confirmation)) },
            text = { Text(stringResource(R.string.ex_highlight_reset_description)) },
            confirmButton = {
                Button(
                    onClick = {
                        updateConfig(config.copy(rules = defaultTextHighlightRules()))
                        showResetConfirm = false
                    },
                ) {
                    Text(stringResource(R.string.ex_highlight_reset))
                }
            },
            dismissButton = {
                TextButton(onClick = { showResetConfirm = false }) {
                    Text(stringResource(R.string.ex_core_cancel))
                }
            },
        )
    }
}

@Composable
private fun DualColorDot(
    primary: Color,
    lightColor: Color,
    darkColor: Color,
) {
    Box(
        modifier = Modifier.size(38.dp),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .background(primary),
        )
        Row(
            modifier = Modifier.align(Alignment.BottomEnd),
            horizontalArrangement = Arrangement.spacedBy((-4).dp),
        ) {
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(lightColor),
            )
            Box(
                modifier = Modifier
                    .size(12.dp)
                    .clip(CircleShape)
                    .background(darkColor),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TextHighlightRuleSheet(
    initial: TextHighlightRule?,
    onDismiss: () -> Unit,
    onSave: (TextHighlightRule) -> Unit,
    onDelete: (() -> Unit)?,
) {
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = setOf(SheetValue.Hidden, SheetValue.Expanded),
    )
    val initialName = initial?.localizedName().orEmpty()
    var name by remember(initial, initialName) { mutableStateOf(initialName) }
    var pairsText by remember(initial) { mutableStateOf(initial?.let { formatSymbolPairs(it.pairs) } ?: "【】") }
    var lightHex by remember(initial) { mutableStateOf(initial?.lightColorHex ?: LIGHT_SWATCHES.first()) }
    var darkHex by remember(initial) { mutableStateOf(initial?.darkColorHex ?: DARK_SWATCHES.first()) }
    var bold by remember(initial) { mutableStateOf(initial?.bold ?: false) }
    var italic by remember(initial) { mutableStateOf(initial?.italic ?: false) }
    var includeSymbols by remember(initial) { mutableStateOf(initial?.includeSymbols ?: true) }

    val parsedPairs = remember(pairsText) { parseSymbolPairsInput(pairsText) }
    val validLight = remember(lightHex) { normalizeHexColor(lightHex) }
    val validDark = remember(darkHex) { normalizeHexColor(darkHex) }
    val canSave = name.isNotBlank() && parsedPairs.isNotEmpty() && validLight != null && validDark != null

    val samplePair = parsedPairs.firstOrNull() ?: SymbolPair("【", "】")
    val draftRule = TextHighlightRule(
        id = initial?.id ?: Uuid.random().toString(),
        name = name.ifBlank { stringResource(R.string.ex_highlight_example) },
        enabled = true,
        pairs = listOf(samplePair),
        lightColorHex = validLight ?: "#9A5D10",
        darkColorHex = validDark ?: "#EFC06E",
        bold = bold,
        italic = italic,
        includeSymbols = includeSymbols,
    )
    val previewRaw = stringResource(R.string.ex_highlight_rule_preview, samplePair.open, samplePair.close)

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp)
                .navigationBarsPadding()
                .imePadding(),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = if (initial == null) stringResource(R.string.ex_highlight_add_rule) else stringResource(R.string.ex_highlight_edit_rule),
                    style = MaterialTheme.typography.titleLargeEmphasized,
                )
                if (onDelete != null) {
                    IconButton(onClick = onDelete) {
                        Icon(
                            imageVector = HugeIcons.Delete01,
                            contentDescription = stringResource(R.string.ex_highlight_delete_rule),
                            tint = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                RuleMiniPreview(
                    label = stringResource(R.string.ex_highlight_light_preview),
                    bg = Color(0xFFF7F7FA),
                    fg = Color(0xFF1C1C22),
                    content = MarkdownTextHighlighter.highlight(
                        previewRaw,
                        TextHighlightConfig(enabled = true, rules = listOf(draftRule)),
                        dark = false,
                    ),
                    modifier = Modifier.weight(1f),
                )
                RuleMiniPreview(
                    label = stringResource(R.string.ex_highlight_dark_preview),
                    bg = Color(0xFF1A1B1E),
                    fg = Color(0xFFE6E6EC),
                    content = MarkdownTextHighlighter.highlight(
                        previewRaw,
                        TextHighlightConfig(enabled = true, rules = listOf(draftRule)),
                        dark = true,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }

            OutlinedTextField(
                value = name,
                onValueChange = { name = it },
                label = { Text(stringResource(R.string.ex_highlight_rule_name)) },
                placeholder = { Text(stringResource(R.string.ex_highlight_rule_name_hint)) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = pairsText,
                onValueChange = { pairsText = it },
                label = { Text(stringResource(R.string.ex_highlight_punctuation_pairs)) },
                placeholder = { Text(stringResource(R.string.ex_highlight_punctuation_pairs_hint)) },
                supportingText = {
                    Text(
                        if (parsedPairs.isEmpty()) {
                            stringResource(R.string.ex_highlight_punctuation_pairs_help)
                        } else {
                            stringResource(R.string.ex_highlight_punctuation_pairs_found, parsedPairs.size, formatSymbolPairs(parsedPairs))
                        },
                    )
                },
                isError = pairsText.isNotBlank() && parsedPairs.isEmpty(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth(),
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                QUICK_SYMBOL_TOKENS.forEach { token ->
                    val tokenPairs = remember(token) { parseSymbolPairsInput(token) }
                    val active = tokenPairs.isNotEmpty() && tokenPairs.all { it in parsedPairs }
                    FilterChip(
                        selected = active,
                        onClick = {
                            val next = if (active) {
                                parsedPairs.filterNot { it in tokenPairs }
                            } else {
                                (parsedPairs + tokenPairs).distinct()
                            }
                            pairsText = formatSymbolPairs(next)
                        },
                        label = { Text(token.replace("|", "")) },
                    )
                }
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                FilterChip(
                    selected = bold,
                    onClick = { bold = !bold },
                    label = { Text(stringResource(R.string.ex_highlight_bold)) },
                )
                FilterChip(
                    selected = italic,
                    onClick = { italic = !italic },
                    label = { Text(stringResource(R.string.ex_highlight_italic)) },
                )
                FilterChip(
                    selected = includeSymbols,
                    onClick = { includeSymbols = !includeSymbols },
                    label = { Text(stringResource(R.string.ex_highlight_include_punctuation)) },
                )
            }

            ColorPaletteField(
                title = stringResource(R.string.ex_highlight_light_color),
                swatches = LIGHT_SWATCHES,
                hex = lightHex,
                onHexChange = { lightHex = it },
                isError = lightHex.isNotBlank() && validLight == null,
            )

            ColorPaletteField(
                title = stringResource(R.string.ex_highlight_dark_color),
                swatches = DARK_SWATCHES,
                hex = darkHex,
                onHexChange = { darkHex = it },
                isError = darkHex.isNotBlank() && validDark == null,
            )

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp, bottom = 16.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                FilledTonalButton(
                    onClick = onDismiss,
                    modifier = Modifier.weight(1f),
                    colors = ButtonDefaults.filledTonalButtonColors(),
                ) {
                    Text(stringResource(R.string.ex_core_cancel))
                }
                Button(
                    onClick = {
                        if (canSave) {
                            onSave(
                                TextHighlightRule(
                                    id = initial?.id ?: Uuid.random().toString(),
                                    name = if (initial != null && name.trim() == initialName) initial.name else name.trim(),
                                    enabled = initial?.enabled ?: true,
                                    pairs = parsedPairs,
                                    lightColorHex = validLight,
                                    darkColorHex = validDark,
                                    bold = bold,
                                    italic = italic,
                                    includeSymbols = includeSymbols,
                                ),
                            )
                        }
                    },
                    enabled = canSave,
                    modifier = Modifier.weight(1f),
                ) {
                    Text(stringResource(R.string.ex_core_save))
                }
            }
        }
    }
}

@Composable
private fun RuleMiniPreview(
    label: String,
    bg: Color,
    fg: Color,
    content: String,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(14.dp),
        color = bg,
        contentColor = fg,
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = fg.copy(alpha = 0.65f),
            )
            MaterialMarkdown(
                content = content,
                style = MaterialTheme.typography.bodySmall.copy(color = fg),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ColorPaletteField(
    title: String,
    swatches: List<String>,
    hex: String,
    onHexChange: (String) -> Unit,
    isError: Boolean,
) {
    val normalized = normalizeHexColor(hex)
    val previewColor = Color(parseHexColorArgb(hex, 0xFF888888))
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.SemiBold,
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            swatches.forEach { swatch ->
                val selected = normalized.equals(swatch, ignoreCase = true)
                val color = Color(parseHexColorArgb(swatch, 0xFF888888))
                Box(
                    modifier = Modifier
                        .size(30.dp)
                        .clip(CircleShape)
                        .background(color)
                        .clickable { onHexChange(swatch) },
                    contentAlignment = Alignment.Center,
                ) {
                    if (selected) {
                        Box(
                            modifier = Modifier
                                .size(11.dp)
                                .clip(CircleShape)
                                .background(Color.White),
                        )
                    }
                }
            }
        }
        OutlinedTextField(
            value = hex,
            onValueChange = { if (it.length <= 7) onHexChange(it) },
            placeholder = { Text("#RRGGBB") },
            leadingIcon = {
                Box(
                    modifier = Modifier
                        .size(20.dp)
                        .clip(CircleShape)
                        .background(previewColor),
                )
            },
            isError = isError,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
    }
    Spacer(Modifier.height(2.dp))
}
