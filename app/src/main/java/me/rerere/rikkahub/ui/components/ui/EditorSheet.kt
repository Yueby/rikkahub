package me.rerere.rikkahub.ui.components.ui

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationEndReason
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.clickable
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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.ArrowDown01
import me.rerere.hugeicons.stroke.ArrowLeft01
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.modifier.maxHeightFraction
import me.rerere.ui.components.RikkaConfirmDialog

internal const val EDITOR_SHEET_CONTAINER_TAG = "editor_sheet_container"
internal const val EDITOR_SHEET_DRAG_HANDLE_TAG = "editor_sheet_drag_handle"
private const val EDITOR_SHEET_MAX_HEIGHT_FRACTION = 0.92f
private const val SHEET_HEIGHT_UNSET = -1
internal val LocalSheetDismissRequest = compositionLocalOf<() -> Unit> { {} }
internal val LocalSheetCanSubmit = compositionLocalOf<() -> Boolean> { { true } }
internal val LocalEditorPageConfirm = compositionLocalOf<() -> Unit> { {} }
private val LocalSheetDismissEnabled = compositionLocalOf { true }
private val LocalEditorSheetHasDragHandle = compositionLocalOf { false }
private val LocalEditorSheetCancelHandler = compositionLocalOf<(() -> Unit)?> { null }

@Composable
internal fun GuardedModalBottomSheet(
    onDismiss: () -> Unit,
    onBack: (() -> Unit)? = null,
    dismissEnabled: Boolean = true,
    hasUnsavedChanges: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val scope = rememberCoroutineScope()
    val currentOnDismiss = rememberUpdatedState(onDismiss)
    val currentOnBack = rememberUpdatedState(onBack)
    val canDismiss = rememberUpdatedState(dismissEnabled)
    val isDirty = rememberUpdatedState(hasUnsavedChanges)
    val currentFocusManager = rememberUpdatedState(LocalFocusManager.current)

    var showDiscardDialog by remember { mutableStateOf(false) }
    var pointerDown by remember { mutableStateOf(false) }
    var pendingDismiss by remember { mutableStateOf(false) }
    var hidingRoot by remember { mutableStateOf(false) }
    var rootDismissDelivered by remember { mutableStateOf(false) }

    // 同一帧排队的点击可能早于按钮重组，提交回调也要读取最新关闭状态。
    val canSubmit = remember {
        { !pendingDismiss && !showDiscardDialog && !hidingRoot && !rootDismissDelivered }
    }

    // 拖动过半时也会询问 Hidden。按住期间只否决，松手后的 fling 和遮罩请求才排队。
    val enabledValues = remember { setOf(SheetValue.Hidden, SheetValue.Expanded) }
    val confirmValueChange: (SheetValue) -> Boolean = remember {
        { targetValue ->
            when {
                targetValue != SheetValue.Hidden -> true
                !canDismiss.value || rootDismissDelivered -> false
                hidingRoot -> true
                showDiscardDialog || pendingDismiss -> false
                isDirty.value || currentOnBack.value != null -> {
                    if (!pointerDown) pendingDismiss = true
                    false
                }

                else -> true
            }
        }
    }
    val sheetState = rememberBottomSheetState(
        initialValue = SheetValue.Hidden,
        enabledValues = enabledValues,
        confirmValueChange = confirmValueChange,
    )

    fun deliverRootDismiss() {
        if (!canDismiss.value || rootDismissDelivered || sheetState.isVisible) return
        rootDismissDelivered = true
        currentFocusManager.value.clearFocus()
        currentOnDismiss.value()
    }

    fun performConfirmedClose() {
        if (!canDismiss.value || hidingRoot || rootDismissDelivered) return
        currentFocusManager.value.clearFocus()
        val back = currentOnBack.value
        if (back != null) {
            back()
        } else {
            hidingRoot = true
            scope.launch {
                try {
                    sheetState.hide()
                    deliverRootDismiss()
                } finally {
                    hidingRoot = false
                }
            }
        }
    }

    val requestDismiss: () -> Unit = remember(sheetState) {
        {
            if (canDismiss.value && canSubmit()) {
                if (isDirty.value) {
                    currentFocusManager.value.clearFocus()
                    showDiscardDialog = true
                } else {
                    performConfirmedClose()
                }
            }
        }
    }

    LaunchedEffect(sheetState) {
        snapshotFlow { sheetState.currentValue }.collect { value ->
            if (value == SheetValue.Expanded) {
                rootDismissDelivered = false
            }
        }
    }

    LaunchedEffect(dismissEnabled, hasUnsavedChanges) {
        if (!dismissEnabled || !hasUnsavedChanges) {
            showDiscardDialog = false
        }
    }

    LaunchedEffect(dismissEnabled, sheetState) {
        if (!dismissEnabled && sheetState.targetValue == SheetValue.Hidden) {
            sheetState.show()
        }
    }

    LaunchedEffect(pendingDismiss, sheetState, pointerDown, dismissEnabled) {
        if (!pendingDismiss) return@LaunchedEffect
        while (!pointerDown && canDismiss.value && (isDirty.value || currentOnBack.value != null)) {
            // 原生 fling 可能抢占回弹，只取消本次尝试，保留同一次关闭请求。
            val attempt = launch { sheetState.expand() }
            attempt.join()
            ensureActive()
            if (pointerDown || !canDismiss.value || (!isDirty.value && currentOnBack.value == null)) break
            if (!attempt.isCancelled &&
                sheetState.currentValue == SheetValue.Expanded &&
                sheetState.targetValue == SheetValue.Expanded &&
                !sheetState.isAnimationRunning
            ) {
                pendingDismiss = false
                requestDismiss()
                return@LaunchedEffect
            }
            // 竞争期间每帧最多重试一次，避免在主线程空转。
            withFrameNanos { }
        }
        pendingDismiss = false
    }

    ModalBottomSheet(
        onDismissRequest = {
            if (!canDismiss.value || rootDismissDelivered || hidingRoot || pendingDismiss || showDiscardDialog) {
                return@ModalBottomSheet
            }
            if (isDirty.value || currentOnBack.value != null) {
                pendingDismiss = true
            } else {
                deliverRootDismiss()
            }
        },
        sheetState = sheetState,
        sheetGesturesEnabled = dismissEnabled,
        dragHandle = null,
        // 交由内部 BackHandler 接管系统返回，确保子页按返回键只回退一级并统一经过未保存拦截
        properties = ModalBottomSheetProperties(shouldDismissOnBackPress = false),
    ) {
        BackHandler(onBack = requestDismiss)

        CompositionLocalProvider(
            LocalSheetDismissRequest provides requestDismiss,
            LocalSheetCanSubmit provides canSubmit,
            LocalSheetDismissEnabled provides dismissEnabled,
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    // 跟随面板内容移动，避免外层在锚点偏移前拦截遮罩点击。
                    .pointerInput(Unit) {
                        try {
                            awaitPointerEventScope {
                                while (true) {
                                    pointerDown = awaitPointerEvent(PointerEventPass.Initial).changes.any { it.pressed }
                                }
                            }
                        } finally {
                            pointerDown = false
                        }
                    },
                horizontalAlignment = Alignment.CenterHorizontally,
                content = content,
            )
        }
    }

    RikkaConfirmDialog(
        show = showDiscardDialog,
        title = stringResource(R.string.sheet_discard_title),
        confirmText = stringResource(R.string.sheet_discard_confirm),
        dismissText = stringResource(R.string.sheet_keep_editing),
        onConfirm = {
            if (!canDismiss.value) return@RikkaConfirmDialog
            showDiscardDialog = false
            performConfirmedClose()
        },
        onDismiss = { showDiscardDialog = false },
        destructive = true,
    )
}

@Composable
internal fun <T : Any> EditorSheet(
    page: T,
    onDismiss: () -> Unit,
    onBack: (() -> Unit)? = null,
    dismissEnabled: Boolean = true,
    hasUnsavedChanges: Boolean = false,
    content: @Composable (T) -> Unit,
) {
    val currentPage = rememberUpdatedState(page)
    val pageActive = remember(page) { mutableStateOf(true) }
    val currentOnBack = rememberUpdatedState(onBack)
    val currentFocusManager = rememberUpdatedState(LocalFocusManager.current)

    var lastPage by remember { mutableStateOf(page) }
    LaunchedEffect(page) {
        if (lastPage != page) {
            lastPage = page
            currentFocusManager.value.clearFocus()
        }
    }

    GuardedModalBottomSheet(
        onDismiss = onDismiss,
        onBack = onBack?.let { back ->
            {
                // 在父页重组之前就拦截仍排在队列里的按钮和输入法事件。
                pageActive.value = false
                back()
            }
        },
        dismissEnabled = dismissEnabled,
        hasUnsavedChanges = hasUnsavedChanges,
    ) {
        val requestDismiss = LocalSheetDismissRequest.current
        val canSubmit = LocalSheetCanSubmit.current
        Column(
            modifier = Modifier
                .testTag(EDITOR_SHEET_CONTAINER_TAG)
                .fillMaxWidth()
                .maxHeightFraction(EDITOR_SHEET_MAX_HEIGHT_FRACTION)
                .imePadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val handle = Modifier.testTag(EDITOR_SHEET_DRAG_HANDLE_TAG)
            val closeLabel = stringResource(R.string.ex_ext_close)
            BottomSheetDefaults.DragHandle(
                modifier = if (onBack == null) {
                    handle
                        .semantics { contentDescription = closeLabel }
                        .clickable(enabled = dismissEnabled, role = Role.Button, onClick = requestDismiss)
                } else {
                    handle
                },
            )
            CompositionLocalProvider(LocalEditorSheetHasDragHandle provides true) {
                AnimatedContent(
                    targetState = page,
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth(),
                    contentAlignment = Alignment.TopCenter,
                    transitionSpec = sheetPageTransitionSpec { initialState, targetState ->
                        isForwardTransition(
                            initialState = initialState,
                            targetState = targetState,
                            hasBack = currentOnBack.value != null,
                        )
                    },
                    label = "EditorSheetNavigation",
                ) { targetPage ->
                    val handlePageCancel = remember(targetPage, requestDismiss) {
                        {
                            if (currentPage.value == targetPage) {
                                requestDismiss()
                            }
                        }
                    }
                    val canSubmitPage = remember(targetPage, canSubmit, pageActive) {
                        { pageActive.value && currentPage.value == targetPage && canSubmit() }
                    }
                    CompositionLocalProvider(
                        LocalEditorSheetCancelHandler provides handlePageCancel,
                        LocalSheetCanSubmit provides canSubmitPage,
                    ) {
                        content(targetPage)
                    }
                }
            }
        }
    }
}

@Composable
internal fun <T> sheetPageTransitionSpec(
    isForward: (initialState: T, targetState: T) -> Boolean,
): AnimatedContentTransitionScope<T>.() -> ContentTransform {
    val effectsSpec = MaterialTheme.motionScheme.fastEffectsSpec<Float>()
    val sizeSpec = MaterialTheme.motionScheme.slowEffectsSpec<IntSize>()
    return {
        val transition = if (isForward(initialState, targetState)) {
            (slideInHorizontally { it } + fadeIn(effectsSpec)) togetherWith
                (slideOutHorizontally { -it } + fadeOut(effectsSpec))
        } else {
            (slideInHorizontally { -it } + fadeIn(effectsSpec)) togetherWith
                (slideOutHorizontally { it } + fadeOut(effectsSpec))
        }
        transition using SizeTransform(
            clip = true,
            sizeAnimationSpec = { _, _ -> sizeSpec },
        )
    }
}

/**
 * 平滑过渡同一页面内的高度变化，避免内容增减时底部面板瞬时跳动。
 *
 * 仅对内容自身引起的高度变化执行无过冲动画；由可用最大高度变化（如输入法弹出/收起或窗口尺寸变化）
 * 引起的高度裁剪会直接跟随，避免对 IME 叠加二次动画。
 */
@Composable
internal fun Modifier.animateSheetContentHeight(
    animationSpec: FiniteAnimationSpec<Int> = MaterialTheme.motionScheme.slowEffectsSpec(),
): Modifier = clipToBounds().then(SheetHeightAnimationElement(animationSpec))

private data class SheetHeightAnimationElement(
    val animationSpec: FiniteAnimationSpec<Int>,
) : ModifierNodeElement<SheetHeightAnimationNode>() {
    override fun create(): SheetHeightAnimationNode = SheetHeightAnimationNode(animationSpec)

    override fun update(node: SheetHeightAnimationNode) {
        node.animationSpec = animationSpec
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "animateSheetContentHeight"
        properties["animationSpec"] = animationSpec
    }
}

private class SheetHeightAnimationNode(
    var animationSpec: FiniteAnimationSpec<Int>,
) : Modifier.Node(), LayoutModifierNode {
    private var anim: Animatable<Int, AnimationVector1D>? = null
    private var animJob: Job? = null
    private var settledHeight: Int = SHEET_HEIGHT_UNSET
    private var targetHeight: Int = SHEET_HEIGHT_UNSET
    private var lastMaxHeight: Int = SHEET_HEIGHT_UNSET

    override fun onReset() {
        super.onReset()
        resetState()
    }

    override fun onDetach() {
        super.onDetach()
        resetState()
    }

    private fun resetState() {
        animJob?.cancel()
        animJob = null
        anim = null
        settledHeight = SHEET_HEIGHT_UNSET
        targetHeight = SHEET_HEIGHT_UNSET
        lastMaxHeight = SHEET_HEIGHT_UNSET
    }

    override fun MeasureScope.measure(
        measurable: Measurable,
        constraints: Constraints,
    ): MeasureResult {
        val placeable = measurable.measure(constraints)
        val measuredHeight = placeable.height
        val maxHeight = constraints.maxHeight

        if (isLookingAhead) {
            return layout(placeable.width, measuredHeight) {
                placeable.placeRelative(0, 0)
            }
        }

        val resolvedHeight = resolveHeight(measuredHeight, maxHeight)
        val layoutHeight = constraints.constrainHeight(resolvedHeight)
        return layout(placeable.width, layoutHeight) {
            placeable.placeRelative(0, 0)
        }
    }

    private fun resolveHeight(measuredHeight: Int, maxHeight: Int): Int {
        if (settledHeight == SHEET_HEIGHT_UNSET) {
            settledHeight = measuredHeight
            targetHeight = measuredHeight
            lastMaxHeight = maxHeight
            return measuredHeight
        }

        val prevMaxHeight = lastMaxHeight
        lastMaxHeight = maxHeight

        if (prevMaxHeight != maxHeight && (targetHeight >= prevMaxHeight || measuredHeight >= maxHeight)) {
            animJob?.cancel()
            animJob = null
            anim = null
            settledHeight = measuredHeight
            targetHeight = measuredHeight
            return measuredHeight
        }

        if (measuredHeight != targetHeight) {
            val currentAnim = anim
            val startHeight = currentAnim?.value ?: settledHeight
            val animator = currentAnim ?: Animatable(
                initialValue = startHeight,
                typeConverter = Int.VectorConverter,
                visibilityThreshold = 1,
            ).also { anim = it }
            targetHeight = measuredHeight
            animJob?.cancel()
            animJob = coroutineScope.launch {
                val result = animator.animateTo(
                    targetValue = measuredHeight,
                    animationSpec = animationSpec,
                )
                if (result.endReason == AnimationEndReason.Finished && targetHeight == measuredHeight) {
                    settledHeight = measuredHeight
                }
            }
            return animator.value
        }

        val currentAnim = anim
        return if (currentAnim != null) {
            val value = currentAnim.value
            if (!currentAnim.isRunning && value == measuredHeight) {
                settledHeight = measuredHeight
                anim = null
            }
            value
        } else {
            settledHeight = measuredHeight
            measuredHeight
        }
    }
}

@Suppress("UNCHECKED_CAST")
private fun <T : Any> isForwardTransition(
    initialState: T,
    targetState: T,
    hasBack: Boolean,
): Boolean {
    if (!hasBack) return false
    if (initialState is Comparable<*> && targetState is Comparable<*> && initialState::class == targetState::class) {
        return (targetState as Comparable<Any>).compareTo(initialState) > 0
    }
    return true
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
    scrollState: ScrollState? = rememberScrollState(),
    cancelEnabled: Boolean = true,
    // 分页表单由各页自行滚动，分隔线仍跟随当前页。
    dividerScrollState: ScrollState? = scrollState,
    actions: @Composable RowScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit,
) {
    val sheetCancelHandler = LocalEditorSheetCancelHandler.current
    val effectiveCancelEnabled = cancelEnabled && LocalSheetDismissEnabled.current
    val effectiveOnCancel = sheetCancelHandler ?: onCancel
    val canSubmit = LocalSheetCanSubmit.current
    val confirm: () -> Unit = {
        if (confirmEnabled && canSubmit()) onConfirm?.invoke()
    }

    Column(modifier = Modifier.fillMaxWidth()) {
        EditorPageHeader(
            title = title,
            subtitle = subtitle,
            isChild = isChild,
            cancelEnabled = effectiveCancelEnabled,
            cancelText = cancelText,
            showBottomDivider = dividerScrollState?.canScrollBackward == true,
            onCancel = effectiveOnCancel,
            actions = actions,
        )

        Column(
            modifier = Modifier
                .weight(1f, fill = false)
                .fillMaxWidth()
                .animateSheetContentHeight()
                .then(if (scrollState == null) Modifier else Modifier.verticalScroll(scrollState))
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            CompositionLocalProvider(LocalEditorPageConfirm provides confirm) { content() }
        }

        if (onConfirm != null) {
            EditorPageFooter(
                showTopDivider = dividerScrollState?.canScrollForward == true,
                cancelEnabled = effectiveCancelEnabled,
                cancelText = cancelText,
                confirmText = confirmText,
                confirmEnabled = confirmEnabled && canSubmit(),
                onCancel = effectiveOnCancel,
                onConfirm = confirm,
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
                    end = if (!isChild && !hasDragHandle) 8.dp else 12.dp,
                    top = if (hasDragHandle) 0.dp else 12.dp,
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
                if (!isChild && !hasDragHandle) {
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
