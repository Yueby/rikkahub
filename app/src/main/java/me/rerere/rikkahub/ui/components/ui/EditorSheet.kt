package me.rerere.rikkahub.ui.components.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.ModalBottomSheetProperties
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.modifier.maxHeightFraction

internal const val EDITOR_SHEET_CONTAINER_TAG = "editor_sheet_container"
internal const val EDITOR_SHEET_DRAG_HANDLE_TAG = "editor_sheet_drag_handle"
private const val EDITOR_SHEET_MAX_HEIGHT_FRACTION = 0.92f
private val LocalEditorSheetHasDragHandle = compositionLocalOf { false }

@Composable
internal fun <T : Any> EditorSheet(
    page: T,
    onDismiss: () -> Unit,
    onBack: (() -> Unit)? = null,
    dismissEnabled: Boolean = true,
    swipeToDismiss: Boolean = false,
    content: @Composable (T) -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentOnDismiss = rememberUpdatedState(onDismiss)
    val currentOnBack = rememberUpdatedState(onBack)
    val canDismiss = rememberUpdatedState(dismissEnabled)
    val currentFocusManager = rememberUpdatedState(LocalFocusManager.current)
    // 仅明确声明的简单根页在非忙碌态恢复原生下滑关闭，子页与编辑根页保持防误触
    val gesturesEnabled = swipeToDismiss && onBack == null && dismissEnabled

    // 保持 confirmValueChange 和 enabledValues 引用稳定，避免 rememberBottomSheetState 重建并回落到 Hidden；
    // 内部统一通过 rememberUpdatedState 读取最新回调，避免切页后捕获过期闭包。
    val enabledValues = remember { setOf(SheetValue.Hidden, SheetValue.Expanded) }
    val confirmValueChange: (SheetValue) -> Boolean = remember(currentOnBack, currentFocusManager) {
        { targetValue ->
            if (targetValue == SheetValue.Hidden && !canDismiss.value) {
                false
            } else if (targetValue == SheetValue.Hidden) {
                currentFocusManager.value.clearFocus()
                val back = currentOnBack.value
                if (back != null) {
                    back()
                    false
                } else {
                    true
                }
            } else {
                true
            }
        }
    }
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = enabledValues,
        confirmValueChange = confirmValueChange,
    )

    var lastPage by remember { mutableStateOf(page) }
    LaunchedEffect(page) {
        if (lastPage != page) {
            lastPage = page
            currentFocusManager.value.clearFocus()
        }
    }

    var dismissJob by remember { mutableStateOf<Job?>(null) }

    ModalBottomSheet(
        onDismissRequest = {
            if (!canDismiss.value) return@ModalBottomSheet
            currentFocusManager.value.clearFocus()
            val back = currentOnBack.value
            if (back != null) {
                back()
                scope.launch { sheetState.show() }
            } else {
                currentOnDismiss.value()
            }
        },
        sheetState = sheetState,
        sheetGesturesEnabled = gesturesEnabled,
        dragHandle = null,
        // 交由内部 BackHandler 接管系统返回，确保子页按返回键只回退一级而不是直接关闭整个面板
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        BackHandler {
            if (!canDismiss.value) return@BackHandler
            currentFocusManager.value.clearFocus()
            val back = currentOnBack.value
            if (back != null) {
                back()
            } else if (dismissJob?.isActive != true) {
                dismissJob = scope.launch {
                    sheetState.hide()
                    currentOnDismiss.value()
                }
            }
        }

        val motionScheme = MaterialTheme.motionScheme
        Column(
            modifier = Modifier
                .testTag(EDITOR_SHEET_CONTAINER_TAG)
                .fillMaxWidth()
                .maxHeightFraction(EDITOR_SHEET_MAX_HEIGHT_FRACTION)
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            AnimatedVisibility(
                visible = gesturesEnabled,
                enter = expandVertically(motionScheme.fastSpatialSpec()) +
                    fadeIn(motionScheme.fastEffectsSpec()),
                exit = shrinkVertically(motionScheme.fastSpatialSpec()) +
                    fadeOut(motionScheme.fastEffectsSpec()),
                label = "EditorSheetDragHandle",
            ) {
                BottomSheetDefaults.DragHandle(
                    modifier = Modifier.testTag(EDITOR_SHEET_DRAG_HANDLE_TAG),
                )
            }
            CompositionLocalProvider(LocalEditorSheetHasDragHandle provides gesturesEnabled) {
                AnimatedContent(
                    targetState = page,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                    transitionSpec = {
                        val spatialSpec = motionScheme.defaultSpatialSpec<IntOffset>()
                        val sizeSpatialSpec = motionScheme.defaultSpatialSpec<IntSize>()
                        val enterEffectsSpec = motionScheme.defaultEffectsSpec<Float>()
                        val exitEffectsSpec = motionScheme.fastEffectsSpec<Float>()
                        // 目前页面均为根页 <-> 子页两层，直接按目标页是否存在返回层级决定前进或后退方向
                        val forward = currentOnBack.value != null
                        val enter = slideInHorizontally(spatialSpec) { width ->
                            if (forward) width / 3 else -width / 4
                        } + fadeIn(enterEffectsSpec)
                        val exit = slideOutHorizontally(spatialSpec) { width ->
                            if (forward) -width / 4 else width / 3
                        } + fadeOut(exitEffectsSpec)
                        (enter togetherWith exit).using(
                            SizeTransform(
                                clip = true,
                                sizeAnimationSpec = { _, _ -> sizeSpatialSpec },
                            ),
                        )
                    },
                    label = "EditorSheetNavigation",
                ) { targetPage ->
                    content(targetPage)
                }
            }
        }
    }
}

@Composable
internal fun EditorPage(
    title: String,
    onCancel: () -> Unit,
    onConfirm: (() -> Unit)? = null,
    confirmEnabled: Boolean = true,
    confirmText: String = stringResource(R.string.prompt_page_confirm),
    cancelText: String = stringResource(R.string.cancel),
    subtitle: String? = null,
    isChild: Boolean = false,
    scrollState: ScrollState = rememberScrollState(),
    cancelEnabled: Boolean = true,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        EditorPageHeader(
            title = title,
            subtitle = subtitle,
            isChild = isChild,
            cancelEnabled = cancelEnabled,
            cancelText = cancelText,
            showBottomDivider = scrollState.canScrollBackward,
            onCancel = onCancel,
            actions = actions,
        )

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .verticalScroll(scrollState)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            content = content,
        )

        if (onConfirm != null) {
            EditorPageFooter(
                showTopDivider = scrollState.canScrollForward,
                cancelEnabled = cancelEnabled,
                cancelText = cancelText,
                confirmText = confirmText,
                confirmEnabled = confirmEnabled,
                onCancel = onCancel,
                onConfirm = onConfirm,
            )
        }
    }
}

@Composable
private fun EditorPageHeader(
    title: String,
    subtitle: String?,
    isChild: Boolean,
    cancelEnabled: Boolean,
    cancelText: String,
    showBottomDivider: Boolean,
    onCancel: () -> Unit,
    actions: @Composable RowScope.() -> Unit,
) {
    val hasDragHandle = LocalEditorSheetHasDragHandle.current
    val dividerAlpha by animateFloatAsState(
        targetValue = if (showBottomDivider) 0.5f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "EditorPageHeaderDividerAlpha",
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(
                    start = if (isChild) 12.dp else 20.dp,
                    end = if (isChild) 12.dp else 8.dp,
                    top = if (!isChild && hasDragHandle) 0.dp else 12.dp,
                    bottom = 8.dp,
                ),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (isChild) {
                FilledTonalIconButton(
                    onClick = onCancel,
                    enabled = cancelEnabled,
                    shapes = IconButtonDefaults.shapes(),
                    colors = IconButtonDefaults.filledTonalIconButtonColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ),
                ) {
                    Icon(
                        imageVector = HugeIcons.ArrowLeft01,
                        contentDescription = stringResource(R.string.back),
                    )
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.titleLargeEmphasized,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                actions()
                if (!isChild) {
                    IconButton(onClick = onCancel, enabled = cancelEnabled) {
                        Icon(
                            imageVector = HugeIcons.ArrowDown01,
                            contentDescription = cancelText,
                        )
                    }
                }
            }
        }
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = dividerAlpha),
        )
    }
}

@Composable
private fun EditorPageFooter(
    showTopDivider: Boolean,
    cancelEnabled: Boolean,
    cancelText: String,
    confirmText: String,
    confirmEnabled: Boolean,
    onCancel: () -> Unit,
    onConfirm: () -> Unit,
) {
    val dividerAlpha by animateFloatAsState(
        targetValue = if (showTopDivider) 0.5f else 0f,
        animationSpec = MaterialTheme.motionScheme.fastEffectsSpec(),
        label = "EditorPageFooterDividerAlpha",
    )
    Column(modifier = Modifier.fillMaxWidth()) {
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = dividerAlpha),
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            TextButton(onClick = onCancel, enabled = cancelEnabled) {
                Text(cancelText)
            }
            Button(
                onClick = onConfirm,
                enabled = confirmEnabled,
            ) {
                Text(confirmText)
            }
        }
    }
}
