package me.rerere.rikkahub.ui.components.ui

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.rerere.rikkahub.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class EditorSheetTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun discardTitle(): String = composeRule.activity.getString(R.string.sheet_discard_title)
    private fun discardConfirm(): String = composeRule.activity.getString(R.string.sheet_discard_confirm)
    private fun keepEditing(): String = composeRule.activity.getString(R.string.sheet_keep_editing)
    private fun backDescription(): String = composeRule.activity.getString(R.string.back)

    // 面板和确认框各自持有窗口焦点，向当前窗口发送系统返回键。
    private fun pressBack() {
        composeRule.waitForIdle()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        composeRule.waitForIdle()
    }

    private fun tapSheetScrim() {
        val sheetTopPx = with(composeRule.density) {
            composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG)
                .getUnclippedBoundsInRoot()
                .top
                .toPx()
        }
        assertTrue("Expected visible scrim above sheet, sheetTopPx=$sheetTopPx", sheetTopPx > 24f)
        composeRule.onNode(isDialog()).performTouchInput {
            click(Offset(centerX, sheetTopPx * 0.5f))
        }
    }

    private fun sheetHeight(): Dp {
        val bounds = composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).getUnclippedBoundsInRoot()
        return bounds.bottom - bounds.top
    }

    private fun sampleSheetHeightsDuringTransition(
        steps: Int = 30,
        stepMillis: Long = 16L,
        onStep: (Dp) -> Unit = {},
        trigger: () -> Unit,
    ): List<Dp> {
        composeRule.waitForIdle()
        val samples = mutableListOf<Dp>()
        composeRule.mainClock.autoAdvance = false
        try {
            trigger()
            composeRule.mainClock.advanceTimeByFrame()
            samples += sheetHeight().also(onStep)
            repeat(steps) {
                composeRule.mainClock.advanceTimeBy(stepMillis)
                samples += sheetHeight().also(onStep)
            }
        } finally {
            composeRule.mainClock.autoAdvance = true
        }
        composeRule.waitForIdle()
        return samples
    }

    private fun assertSmoothHeightTransition(
        samples: List<Dp>,
        fromHeight: Dp,
        toHeight: Dp,
        growing: Boolean,
        label: String,
    ) {
        val low = if (growing) fromHeight else toHeight
        val high = if (growing) toHeight else fromHeight
        val margin = 8.dp
        val intermediate = samples.filter { it > low + margin && it < high - margin }
        assertTrue(
            "$label expected intermediate height frames strictly between $low and $high, samples=$samples",
            intermediate.isNotEmpty(),
        )
        samples.forEachIndexed { index, height ->
            assertTrue(
                "$label frame $index ($height) must not undershoot $low, samples=$samples",
                height >= low - 1.dp,
            )
            assertTrue(
                "$label frame $index ($height) must not overshoot $high, samples=$samples",
                height <= high + 1.dp,
            )
            if (index > 0) {
                val previous = samples[index - 1]
                if (growing) {
                    assertTrue(
                        "$label height should increase monotonically without bounce ($previous -> $height), samples=$samples",
                        height >= previous - 1.dp,
                    )
                } else {
                    assertTrue(
                        "$label height should decrease monotonically without bounce ($previous -> $height), samples=$samples",
                        height <= previous + 1.dp,
                    )
                }
            }
        }
    }

    @Test
    fun rootDragHandleOffersAccessibleDismissalWithoutFooter() {
        var dismissals = 0
        showSelectorEditor(onDismiss = { dismissals++ })
        val close = composeRule.activity.getString(R.string.ex_ext_close)
        composeRule.onNodeWithContentDescription(close).assertIsEnabled().performClick()
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun selectorPagesShowDragHandleWithoutDuplicateRootArrowAndNavigateWithBackButton() {
        var dismissals = 0
        showSelectorEditor(onDismiss = { dismissals++ })
        val backDesc = backDescription()
        val roots = composeRule.onAllNodes(isRoot()).fetchSemanticsNodes().size

        composeRule.onNodeWithText("Root")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Cancel").assertDoesNotExist()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()

        composeRule.onNodeWithText("Open child").performClick()
        composeRule.onNodeWithText("Child")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onAllNodes(isRoot()).assertCountEquals(roots)
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Cancel").assertDoesNotExist()
        composeRule.onNodeWithContentDescription(backDesc).assertIsDisplayed().performClick()

        composeRule.onNodeWithText("Root").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun multiLevelSwipeDownReturnsOneLevelAtATimeWithoutDuplicateCallbacks() {
        var page by mutableIntStateOf(0)
        var open by mutableStateOf(true)
        var backCalls = 0
        var dismissals = 0

        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    EditorSheet(
                        page = page,
                        onDismiss = {
                            dismissals++
                            open = false
                        },
                        onBack = if (page > 0) {
                            {
                                backCalls++
                                page -= 1
                            }
                        } else {
                            null
                        },
                    ) { current ->
                        EditorPage(
                            title = "Level $current",
                            isChild = current > 0,
                            onCancel = {
                                if (current > 0) {
                                    backCalls++
                                    page -= 1
                                } else {
                                    dismissals++
                                    open = false
                                }
                            },
                            cancelText = "Cancel",
                        ) {
                            Spacer(modifier = Modifier.height(160.dp))
                            if (current < 2) {
                                Button(onClick = { page = current + 1 }) {
                                    Text("Next $current")
                                }
                            }
                        }
                    }
                } else {
                    Text("Closed")
                }
            }
        }

        composeRule.onNodeWithText("Next 0").performClick()
        composeRule.onNodeWithText("Level 1").assertIsDisplayed()
        composeRule.onNodeWithText("Next 1").performClick()
        composeRule.onNodeWithText("Level 2").assertIsDisplayed()

        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        composeRule.onNodeWithText("Level 1").assertIsDisplayed()
        composeRule.onNodeWithText("Closed").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(1, backCalls)
            assertEquals(0, dismissals)
        }

        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        composeRule.onNodeWithText("Level 0").assertIsDisplayed()
        composeRule.onNodeWithText("Closed").assertDoesNotExist()
        composeRule.runOnIdle {
            assertEquals(2, backCalls)
            assertEquals(0, dismissals)
        }

        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(2, backCalls)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun dragBeforeReleaseAndBelowThresholdDoNotTriggerDiscardOrDismiss() {
        var dirty by mutableStateOf(true)
        var open by mutableStateOf(true)
        var dismissals = 0

        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    EditorSheet(
                        page = 0,
                        onDismiss = {
                            dismissals++
                            open = false
                        },
                        hasUnsavedChanges = dirty,
                    ) {
                        EditorPage(
                            title = "Draft",
                            onCancel = { open = false },
                            onConfirm = { open = false },
                            cancelText = "Cancel",
                            confirmText = "Save",
                        ) {
                            Text("Editable body")
                            Spacer(modifier = Modifier.height(220.dp))
                        }
                    }
                } else {
                    Text("Closed")
                }
            }
        }

        // 未达位置与速度阈值：松手后回弹，不弹放弃确认也不关闭
        val smallDragPx = with(composeRule.density) { 28.dp.toPx() }
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            val startY = top + 24f
            swipeDown(startY = startY, endY = startY + smallDragPx, durationMillis = 800L)
        }
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.onNodeWithText("Draft").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, dismissals) }

        // 超过阈值但尚未松手：期间不能提前弹确认框或关闭
        val initialBounds = composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).getUnclippedBoundsInRoot()
        val initialTop = initialBounds.top
        val pastThresholdPx = with(composeRule.density) {
            (initialBounds.bottom - initialTop).toPx() * 0.7f
        }
        // 越过半高又拖回原位时不能切页或弹出放弃确认。
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            down(Offset(centerX, top + 24f))
            repeat(12) { moveBy(Offset(0f, pastThresholdPx / 12f), 16L) }
        }
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            repeat(12) { moveBy(Offset(0f, -pastThresholdPx / 12f), 16L) }
            up()
        }
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.onNodeWithText("Draft").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            down(Offset(centerX, top + 24f))
            repeat(12) {
                advanceEventTime(16L)
                moveBy(Offset(0f, pastThresholdPx / 12f))
            }
        }
        composeRule.waitForIdle()
        val draggedTop = composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).getUnclippedBoundsInRoot().top
        assertTrue(
            "Expected sheet to follow finger downward ($initialTop -> $draggedTop)",
            draggedTop - initialTop > 60.dp,
        )
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(0, dismissals) }

        // 松手后触发放弃确认框，点击继续编辑保持原页
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput { up() }
        composeRule.onNodeWithText(discardTitle()).assertIsDisplayed()
        composeRule.onNodeWithText(keepEditing()).performClick()
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.onNodeWithText("Draft").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, dismissals) }

        // 变为无未保存修改后，未达阈值不关闭，拖动未松手不关闭，松手后直接关闭一次
        composeRule.runOnIdle { dirty = false }
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            val startY = top + 24f
            swipeDown(startY = startY, endY = startY + smallDragPx, durationMillis = 800L)
        }
        composeRule.onNodeWithText("Draft").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, dismissals) }

        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            down(Offset(centerX, top + 24f))
            repeat(12) {
                advanceEventTime(16L)
                moveBy(Offset(0f, pastThresholdPx / 12f))
            }
        }
        composeRule.waitForIdle()
        composeRule.onNodeWithText("Closed").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(0, dismissals) }

        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput { up() }
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun dirtyRootUnifiedDismissEntriesPromptKeepOrDiscard() {
        var open by mutableStateOf(true)
        var draft by mutableStateOf("Initial")
        var dismissals = 0
        lateinit var sheetWindow: WindowInfo

        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    EditorSheet(
                        page = 0,
                        onDismiss = {
                            dismissals++
                            open = false
                        },
                        hasUnsavedChanges = draft != "Initial",
                    ) {
                        EditorPage(
                            title = "Editing",
                            onCancel = { open = false },
                            onConfirm = { open = false },
                            cancelText = "Cancel",
                            confirmText = "Save",
                        ) {
                            sheetWindow = LocalWindowInfo.current
                            Text(draft)
                            Button(onClick = { draft = "Edited" }) { Text("Edit") }
                            Spacer(modifier = Modifier.height(140.dp))
                        }
                    }
                } else {
                    Text("Closed")
                }
            }
        }

        composeRule.onNodeWithText("Edit").performClick()
        composeRule.onNodeWithText("Edited").assertIsDisplayed()

        // 1. 下拉手势 -> 询问 -> 继续编辑
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        composeRule.onNodeWithText(discardTitle()).assertIsDisplayed()
        composeRule.onNodeWithText(keepEditing()).performClick()
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.onNodeWithText("Edited").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, dismissals) }

        // 2. 底部取消按钮 -> 询问 -> 继续编辑
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText(discardTitle()).assertIsDisplayed()
        composeRule.onNodeWithText(keepEditing()).performClick()
        composeRule.onNodeWithText("Edited").assertIsDisplayed()

        // 3. 系统返回 -> 询问 -> 返回键关确认框保留编辑
        // Compose 空闲时，系统仍可能在把焦点从上一层确认框交还面板。
        composeRule.waitUntil(5_000) { sheetWindow.isWindowFocused }
        pressBack()
        composeRule.waitUntil(5_000) { !sheetWindow.isWindowFocused }
        composeRule.onNodeWithText(discardTitle()).assertIsDisplayed()
        pressBack()
        composeRule.waitUntil(5_000) { sheetWindow.isWindowFocused }
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.onNodeWithText("Edited").assertIsDisplayed()

        // 4. 点击遮罩 -> 询问 -> 放弃修改关闭一次
        tapSheetScrim()
        composeRule.onNodeWithText(discardTitle()).assertIsDisplayed()
        composeRule.onNodeWithText(discardConfirm()).performClick()
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun queuedConfirmIsBlockedDuringDiscardAndBeforeChildRecomposition() {
        var child by mutableStateOf(true)
        var saves = 0
        lateinit var queued: () -> Unit
        composeRule.setContent {
            MaterialExpressiveTheme {
                EditorSheet(
                    page = child,
                    onDismiss = { error("Should return to the parent page") },
                    onBack = if (child) {
                        {
                            child = false
                            queued()
                        }
                    } else {
                        null
                    },
                    hasUnsavedChanges = child,
                ) { isChild ->
                    if (isChild) {
                        EditorPage(
                            title = "Child",
                            isChild = true,
                            onCancel = {},
                            onConfirm = { saves++ },
                        ) {
                            queued = LocalEditorPageConfirm.current
                            Text("Draft")
                        }
                    } else {
                        Text("Parent")
                    }
                }
            }
        }
        composeRule.onNodeWithContentDescription(backDescription()).performClick()
        composeRule.onNodeWithText(discardTitle()).assertIsDisplayed()
        composeRule.runOnIdle { queued() }
        composeRule.onNodeWithText(discardConfirm()).performClick()
        composeRule.onNodeWithText("Parent").assertIsDisplayed()
        composeRule.runOnIdle {
            queued()
            assertEquals(0, saves)
        }
    }

    @Test
    fun confirmSaveIsNotInterceptedWhenDirty() {
        var open by mutableStateOf(true)
        var confirmations = 0
        var dismissals = 0

        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    EditorSheet(
                        page = 0,
                        onDismiss = {
                            dismissals++
                            open = false
                        },
                        hasUnsavedChanges = true,
                    ) {
                        EditorPage(
                            title = "Editing",
                            onCancel = { open = false },
                            onConfirm = {
                                confirmations++
                                open = false
                            },
                            cancelText = "Cancel",
                            confirmText = "Save",
                        ) {
                            Text("Unsaved content")
                        }
                    }
                } else {
                    Text("Saved")
                }
            }
        }

        composeRule.onNodeWithText("Save").performClick()
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.onNodeWithText("Saved").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(1, confirmations)
            assertEquals(0, dismissals)
        }
    }

    @Test
    fun childDirtyDiscardReturnsToParentWithoutAffectingParentDraft() {
        var page by mutableIntStateOf(0)
        var open by mutableStateOf(true)
        var parentDraft by mutableStateOf("Parent initial")
        var childDraft by mutableStateOf("Child initial")
        var backCalls = 0
        var dismissals = 0

        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    val parentDirty = parentDraft != "Parent initial"
                    val childDirty = childDraft != "Child initial"
                    EditorSheet(
                        page = page,
                        onDismiss = {
                            dismissals++
                            open = false
                        },
                        onBack = if (page == 1) {
                            {
                                backCalls++
                                page = 0
                            }
                        } else {
                            null
                        },
                        hasUnsavedChanges = if (page == 1) childDirty else parentDirty,
                    ) { current ->
                        if (current == 0) {
                            EditorPage(
                                title = "Root",
                                onCancel = { open = false },
                                onConfirm = { open = false },
                                cancelText = "Cancel",
                                confirmText = "Save",
                            ) {
                                Text(parentDraft)
                                Button(onClick = { parentDraft = "Parent edited" }) {
                                    Text("Edit parent")
                                }
                                Button(
                                    onClick = {
                                        childDraft = "Child initial"
                                        page = 1
                                    },
                                ) {
                                    Text("Open child")
                                }
                                Spacer(modifier = Modifier.height(120.dp))
                            }
                        } else {
                            EditorPage(
                                title = "Child",
                                isChild = true,
                                onCancel = { page = 0 },
                                onConfirm = { page = 0 },
                                cancelText = "Cancel",
                                confirmText = "Save",
                            ) {
                                Text(childDraft)
                                Button(onClick = { childDraft = "Child edited" }) {
                                    Text("Edit child")
                                }
                                Spacer(modifier = Modifier.height(120.dp))
                            }
                        }
                    }
                } else {
                    Text("Closed")
                }
            }
        }

        composeRule.onNodeWithText("Edit parent").performClick()
        composeRule.onNodeWithText("Parent edited").assertIsDisplayed()
        composeRule.onNodeWithText("Open child").performClick()
        composeRule.onNodeWithText("Child").assertIsDisplayed()
        composeRule.onNodeWithText("Edit child").performClick()
        composeRule.onNodeWithText("Child edited").assertIsDisplayed()

        // 子页脏状态下拉 -> 询问 -> 继续编辑保留子页修改
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        composeRule.onNodeWithText(discardTitle()).assertIsDisplayed()
        composeRule.onNodeWithText(keepEditing()).performClick()
        composeRule.onNodeWithText("Child edited").assertIsDisplayed()

        // 子页取消 -> 询问 -> 放弃修改仅回退到父页且不影响父页草稿
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText(discardTitle()).assertIsDisplayed()
        composeRule.onNodeWithText(discardConfirm()).performClick()
        composeRule.onNodeWithText("Root").assertIsDisplayed()
        composeRule.onNodeWithText("Parent edited").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(1, backCalls)
            assertEquals(0, dismissals)
        }

        // 再次进入子页（未修改）-> 点顶部返回直接回父页不弹确认
        composeRule.onNodeWithText("Open child").performClick()
        composeRule.onNodeWithText("Child initial").assertIsDisplayed()
        composeRule.onNodeWithContentDescription(backDescription()).performClick()
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.onNodeWithText("Root").assertIsDisplayed()
        composeRule.onNodeWithText("Parent edited").assertIsDisplayed()

        // 父页仍有未保存修改 -> 取消需确认 -> 放弃后关闭面板
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText(discardTitle()).assertIsDisplayed()
        composeRule.onNodeWithText(discardConfirm()).performClick()
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(2, backCalls)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun systemBackReturnsFromChildThenDismissesRoot() {
        var dismissals = 0
        showSelectorEditor(onDismiss = { dismissals++ })
        composeRule.onNodeWithText("Open child").performClick()
        composeRule.onNodeWithText("Child").assertIsDisplayed()
        pressBack()
        composeRule.onNodeWithText("Root").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, dismissals) }
        pressBack()
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(1, dismissals) }
    }

    private fun showSelectorEditor(onDismiss: () -> Unit = {}) {
        var page by mutableIntStateOf(0)
        var open by mutableStateOf(true)
        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    EditorSheet(
                        page = page,
                        onDismiss = {
                            open = false
                            onDismiss()
                        },
                        onBack = if (page == 1) ({ page = 0 }) else null,
                    ) { current ->
                        EditorPage(
                            title = if (current == 0) "Root" else "Child",
                            isChild = current == 1,
                            onCancel = { if (current == 1) page = 0 else open = false },
                            cancelText = "Cancel",
                        ) {
                            Spacer(modifier = Modifier.height(140.dp))
                            if (current == 0) {
                                Button(onClick = { page = 1 }) { Text("Open child") }
                            }
                        }
                    }
                } else {
                    Text("Closed")
                }
            }
        }
    }

    @Test
    fun busyEditorBlocksHeaderFooterBackScrimAndSwipeUntilWriteFinishes() {
        var busy by mutableStateOf(true)
        var dirty by mutableStateOf(true)
        var dismissals = 0
        composeRule.setContent {
            MaterialExpressiveTheme {
                EditorSheet(
                    page = 0,
                    onDismiss = { dismissals++ },
                    dismissEnabled = !busy,
                    hasUnsavedChanges = dirty,
                ) {
                    EditorPage(
                        title = "Saving",
                        onCancel = { dismissals++ },
                        onConfirm = {},
                        cancelEnabled = !busy,
                        confirmEnabled = !busy,
                        cancelText = "Cancel",
                        confirmText = "Save",
                    ) {
                        Text("Line 1")
                        Text("Line 2")
                        Text("Line 3")
                        Spacer(modifier = Modifier.height(140.dp))
                    }
                }
            }
        }

        composeRule.onNodeWithText("Cancel").assertIsNotEnabled()
        composeRule.onNodeWithText("Save").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Cancel").assertDoesNotExist()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()

        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        tapSheetScrim()
        pressBack()
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.onNodeWithText("Saving").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, dismissals)
            busy = false
            dirty = false
        }

        composeRule.onNodeWithText("Cancel").assertIsEnabled()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()
        pressBack()
        composeRule.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun guardedModalBottomSheetRoutesLocalDismissRequestWithoutBuiltInDragHandle() {
        var open by mutableStateOf(true)
        var step by mutableIntStateOf(1)
        var backCalls = 0
        var dismissals = 0

        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    GuardedModalBottomSheet(
                        onDismiss = {
                            dismissals++
                            open = false
                        },
                        onBack = if (step > 0) {
                            {
                                backCalls++
                                step = 0
                            }
                        } else {
                            null
                        },
                        hasUnsavedChanges = step == 1,
                    ) {
                        val requestDismiss = LocalSheetDismissRequest.current
                        Text("Step $step")
                        Spacer(modifier = Modifier.height(120.dp))
                        TextButton(onClick = requestDismiss) {
                            Text("Close sheet")
                        }
                    }
                } else {
                    Text("Closed")
                }
            }
        }

        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertDoesNotExist()
        composeRule.onNodeWithText("Step 1").assertIsDisplayed()

        composeRule.onNodeWithText("Close sheet").performClick()
        composeRule.onNodeWithText(discardTitle()).assertIsDisplayed()
        composeRule.onNodeWithText(keepEditing()).performClick()
        composeRule.onNodeWithText("Step 1").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, backCalls)
            assertEquals(0, dismissals)
        }

        composeRule.onNodeWithText("Close sheet").performClick()
        composeRule.onNodeWithText(discardConfirm()).performClick()
        composeRule.onNodeWithText("Step 0").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(1, backCalls)
            assertEquals(0, dismissals)
        }

        composeRule.onNodeWithText("Close sheet").performClick()
        composeRule.onNodeWithText(discardTitle()).assertDoesNotExist()
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(1, backCalls)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun confirmStaysVisibleAndBecomesEnabledAtEndOfLongForm() {
        var enabled by mutableStateOf(false)
        var confirmations = 0
        composeRule.setContent {
            MaterialExpressiveTheme {
                EditorSheet(page = 0, onDismiss = {}) {
                    EditorPage(
                        title = "Form",
                        onCancel = {},
                        onConfirm = { confirmations++ },
                        confirmEnabled = enabled,
                        confirmText = "Save",
                        cancelText = "Cancel",
                    ) {
                        repeat(100) { Text("Field $it") }
                        Button(onClick = { enabled = true }) { Text("Enable") }
                    }
                }
            }
        }

        val save = composeRule.onNodeWithText("Save")
        save.assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText("Enable").performScrollTo().performClick()
        composeRule.onNodeWithText("Field 0").assertIsNotDisplayed()
        composeRule.onNodeWithText("Form").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        save.assertIsDisplayed().assertIsEnabled().performClick()
        composeRule.runOnIdle { assertEquals(1, confirmations) }
    }

    @Test
    fun shortPageWrapsContentWithoutFillingSheetHeight() {
        var windowHeight = 0.dp
        composeRule.setContent {
            MaterialExpressiveTheme {
                EditorSheet(page = 0, onDismiss = {}) {
                    windowHeight = LocalWindowInfo.current.containerDpSize.height
                    EditorPage(
                        title = "Short",
                        onCancel = {},
                        onConfirm = {},
                        confirmText = "Save",
                        cancelText = "Cancel",
                    ) {
                        Text("Only item")
                    }
                }
            }
        }

        composeRule.onNodeWithText("Short").assertIsDisplayed()
        composeRule.onNodeWithText("Only item").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Save").assertIsDisplayed()

        val sheetBounds = composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).getUnclippedBoundsInRoot()
        val sheetHeight = sheetBounds.bottom - sheetBounds.top
        val itemBounds = composeRule.onNodeWithText("Only item").getUnclippedBoundsInRoot()
        val cancelBounds = composeRule.onNodeWithText("Cancel").getUnclippedBoundsInRoot()

        assertTrue("Expected positive window height, was $windowHeight", windowHeight > 0.dp)
        assertTrue(
            "Short sheet ($sheetHeight) should wrap content instead of filling window ($windowHeight)",
            sheetHeight < windowHeight * 0.65f,
        )
        assertTrue(
            "Gap between content (${itemBounds.bottom}) and footer (${cancelBounds.top}) should stay compact",
            cancelBounds.top - itemBounds.bottom < 80.dp,
        )
    }

    @Test
    fun longPageCapsHeightAndScrollsIndependently() {
        var windowHeight = 0.dp
        composeRule.setContent {
            MaterialExpressiveTheme {
                EditorSheet(page = 0, onDismiss = {}) {
                    windowHeight = LocalWindowInfo.current.containerDpSize.height
                    EditorPage(
                        title = "Long",
                        onCancel = {},
                        onConfirm = {},
                        confirmText = "Save",
                        cancelText = "Cancel",
                    ) {
                        repeat(80) { Text("Row $it") }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Long").assertIsDisplayed()
        composeRule.onNodeWithText("Row 0").assertIsDisplayed()
        composeRule.onNodeWithText("Row 79").assertIsNotDisplayed()
        composeRule.onNodeWithText("Save").assertIsDisplayed()

        val sheetBounds = composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).getUnclippedBoundsInRoot()
        val sheetHeight = sheetBounds.bottom - sheetBounds.top
        assertTrue("Expected positive window height, was $windowHeight", windowHeight > 0.dp)
        assertTrue(
            "Long sheet ($sheetHeight) should stay capped at ~92% of window ($windowHeight)",
            sheetHeight <= windowHeight * 0.92f + 1.dp,
        )

        composeRule.onNodeWithText("Row 79").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Row 0").assertIsNotDisplayed()
        composeRule.onNodeWithText("Long").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Save").assertIsDisplayed()
    }

    @Test
    fun switchingBetweenShortAndLongPagesTransitionsAndRestoresHeight() {
        var page by mutableIntStateOf(0)
        var windowHeight = 0.dp
        composeRule.setContent {
            MaterialExpressiveTheme {
                EditorSheet(
                    page = page,
                    onDismiss = {},
                    onBack = if (page == 1) ({ page = 0 }) else null,
                ) { current ->
                    windowHeight = LocalWindowInfo.current.containerDpSize.height
                    if (current == 0) {
                        EditorPage(
                            title = "Short root",
                            onCancel = {},
                            cancelText = "Cancel",
                        ) {
                            Button(onClick = { page = 1 }) { Text("Open long") }
                        }
                    } else {
                        EditorPage(
                            title = "Long child",
                            isChild = true,
                            onCancel = { page = 0 },
                            onConfirm = {},
                            confirmText = "Save",
                            cancelText = "Cancel",
                        ) {
                            repeat(80) { Text("Item $it") }
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Short root").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()
        val initialShortHeight = sheetHeight()

        val growSamples = sampleSheetHeightsDuringTransition {
            composeRule.onNodeWithText("Open long").performClick()
        }
        composeRule.onNodeWithText("Long child").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()
        val longHeight = sheetHeight()

        assertTrue("Expected positive window height, was $windowHeight", windowHeight > 0.dp)
        assertTrue(
            "Long child ($longHeight) should grow substantially taller than short root ($initialShortHeight)",
            longHeight > initialShortHeight + 120.dp,
        )
        assertTrue(
            "Long child ($longHeight) should stay capped at ~92% of window ($windowHeight)",
            longHeight <= windowHeight * 0.92f + 1.dp,
        )
        assertSmoothHeightTransition(
            samples = growSamples,
            fromHeight = initialShortHeight,
            toHeight = longHeight,
            growing = true,
            label = "page switch short->long",
        )

        composeRule.onNodeWithText("Item 79").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Long child").assertIsDisplayed()
        val shrinkSamples = sampleSheetHeightsDuringTransition {
            composeRule.onNodeWithText("Cancel").performClick()
        }

        composeRule.onNodeWithText("Short root").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()
        val restoredShortHeight = sheetHeight()

        assertTrue(
            "Restored short height ($restoredShortHeight) should shrink back from long height ($longHeight)",
            restoredShortHeight < longHeight - 120.dp,
        )
        assertTrue(
            "Restored short height ($restoredShortHeight) should match initial ($initialShortHeight)",
            abs((restoredShortHeight - initialShortHeight).value) <= 2f,
        )
        assertSmoothHeightTransition(
            samples = shrinkSamples,
            fromHeight = longHeight,
            toHeight = restoredShortHeight,
            growing = false,
            label = "page switch long->short",
        )
    }

    @Test
    fun samePageContentGrowthAndShrinkAnimateSmoothlyWithoutOvershoot() {
        var expanded by mutableStateOf(false)
        var windowHeight = 0.dp
        composeRule.setContent {
            MaterialExpressiveTheme {
                EditorSheet(page = 0, onDismiss = {}) {
                    windowHeight = LocalWindowInfo.current.containerDpSize.height
                    EditorPage(
                        title = "Dynamic",
                        onCancel = {},
                        onConfirm = {},
                        confirmText = "Save",
                        cancelText = "Cancel",
                    ) {
                        Text("Primary field")
                        if (expanded) {
                            repeat(80) { Text("Extra row $it") }
                        }
                    }
                }
            }
        }

        composeRule.onNodeWithText("Dynamic").assertIsDisplayed()
        composeRule.onNodeWithText("Primary field").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").assertIsDisplayed()
        composeRule.onNodeWithText("Save").assertIsDisplayed()

        val initialShortHeight = sheetHeight()
        assertTrue("Expected positive window height, was $windowHeight", windowHeight > 0.dp)
        assertTrue(
            "Initial short sheet ($initialShortHeight) should wrap content instead of filling window ($windowHeight)",
            initialShortHeight < windowHeight * 0.65f,
        )

        val growSamples = sampleSheetHeightsDuringTransition(
            onStep = {
                composeRule.onNodeWithText("Dynamic").assertIsDisplayed()
                composeRule.onNodeWithText("Cancel").assertIsDisplayed()
                composeRule.onNodeWithText("Save").assertIsDisplayed()
            },
        ) {
            composeRule.runOnUiThread {
                expanded = true
                Snapshot.sendApplyNotifications()
            }
        }

        val expandedHeight = sheetHeight()
        assertTrue(
            "Expanded same-page sheet ($expandedHeight) should grow substantially taller than short ($initialShortHeight)",
            expandedHeight > initialShortHeight + 120.dp,
        )
        assertTrue(
            "Expanded same-page sheet ($expandedHeight) should stay capped at ~92% of window ($windowHeight)",
            expandedHeight <= windowHeight * 0.92f + 1.dp,
        )
        assertSmoothHeightTransition(
            samples = growSamples,
            fromHeight = initialShortHeight,
            toHeight = expandedHeight,
            growing = true,
            label = "same-page short->long",
        )

        val shrinkSamples = sampleSheetHeightsDuringTransition(
            onStep = {
                composeRule.onNodeWithText("Dynamic").assertIsDisplayed()
                composeRule.onNodeWithText("Cancel").assertIsDisplayed()
                composeRule.onNodeWithText("Save").assertIsDisplayed()
            },
        ) {
            composeRule.runOnUiThread {
                expanded = false
                Snapshot.sendApplyNotifications()
            }
        }

        val restoredShortHeight = sheetHeight()
        assertTrue(
            "Restored same-page height ($restoredShortHeight) should shrink back from expanded ($expandedHeight)",
            restoredShortHeight < expandedHeight - 120.dp,
        )
        assertTrue(
            "Restored same-page height ($restoredShortHeight) should match initial ($initialShortHeight)",
            abs((restoredShortHeight - initialShortHeight).value) <= 2f,
        )
        assertSmoothHeightTransition(
            samples = shrinkSamples,
            fromHeight = expandedHeight,
            toHeight = restoredShortHeight,
            growing = false,
            label = "same-page long->short",
        )
    }
}
