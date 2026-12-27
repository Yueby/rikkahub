package me.rerere.rikkahub.ui.components.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.unit.dp
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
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

    @Test
    fun selectorPagesHideFooterAndNavigateWithHeaderButtons() {
        showSelectorEditor()
        val backDesc = composeRule.activity.getString(R.string.back)
        val roots = composeRule.onAllNodes(isRoot()).fetchSemanticsNodes().size

        composeRule.onNodeWithText("Root")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Cancel").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()

        composeRule.onNodeWithText("Open child").performClick()
        composeRule.onNodeWithText("Child")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
        composeRule.onAllNodes(isRoot()).assertCountEquals(roots)
        composeRule.onNodeWithText("Cancel").assertDoesNotExist()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertDoesNotExist()
        composeRule.onNodeWithContentDescription("Cancel").assertDoesNotExist()
        composeRule.onNodeWithContentDescription(backDesc).assertIsDisplayed().performClick()

        composeRule.onNodeWithText("Root").assertIsDisplayed()
        composeRule.onNodeWithContentDescription("Cancel").performClick()
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
    }

    @Test
    fun childFormCancelDiscardsChildEditAndPreservesParentDraft() {
        var page by mutableIntStateOf(0)
        var open by mutableStateOf(true)
        var parentDraft by mutableStateOf("Parent initial")
        var childDraft by mutableStateOf("Child initial")
        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    EditorSheet(
                        page = page,
                        onDismiss = { open = false },
                        onBack = if (page == 1) ({ page = 0 }) else null,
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

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText("Root").assertIsDisplayed()
        composeRule.onNodeWithText("Parent edited").assertIsDisplayed()

        composeRule.onNodeWithText("Open child").performClick()
        composeRule.onNodeWithText("Child initial").assertIsDisplayed()
        composeRule.onNodeWithText("Child edited").assertDoesNotExist()

        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText("Root").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
    }

    @Test
    fun systemBackReturnsFromChildThenDismissesRoot() {
        showSelectorEditor()
        composeRule.onNodeWithText("Open child").performClick()
        composeRule.onNodeWithText("Child").assertIsDisplayed()
        pressBack()
        composeRule.onNodeWithText("Root").assertIsDisplayed()
        pressBack()
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
    }

    private fun showSelectorEditor() {
        var page by mutableIntStateOf(0)
        var open by mutableStateOf(true)
        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    EditorSheet(
                        page = page,
                        onDismiss = { open = false },
                        onBack = if (page == 1) ({ page = 0 }) else null,
                        swipeToDismiss = page == 0,
                    ) { current ->
                        EditorPage(
                            title = if (current == 0) "Root" else "Child",
                            isChild = current == 1,
                            onCancel = { if (current == 1) page = 0 else open = false },
                            cancelText = "Cancel",
                        ) {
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
    fun busyEditorBlocksHeaderFooterBackAndSwipeUntilWriteFinishes() {
        var busy by mutableStateOf(true)
        var dismissals = 0
        composeRule.setContent {
            MaterialExpressiveTheme {
                EditorSheet(
                    page = 0,
                    onDismiss = { dismissals++ },
                    dismissEnabled = !busy,
                    swipeToDismiss = true,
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
                    }
                }
            }
        }
        composeRule.onNodeWithText("Cancel").assertIsNotEnabled()
        composeRule.onNodeWithText("Save").assertIsNotEnabled()
        composeRule.onNodeWithContentDescription("Cancel").assertIsNotEnabled()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        pressBack()
        composeRule.onNodeWithText("Saving").assertIsDisplayed()
        composeRule.runOnIdle {
            assertEquals(0, dismissals)
            busy = false
        }
        composeRule.onNodeWithText("Cancel").assertIsEnabled()
        composeRule.onNodeWithContentDescription("Cancel").assertIsEnabled()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()
        pressBack()
        composeRule.runOnIdle { assertEquals(1, dismissals) }
    }

    @Test
    fun simpleRootAllowsSwipeDownToDismissAndChildBlocksSwipe() {
        var page by mutableIntStateOf(0)
        var open by mutableStateOf(true)
        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    EditorSheet(
                        page = page,
                        onDismiss = { open = false },
                        onBack = if (page == 1) ({ page = 0 }) else null,
                        swipeToDismiss = page == 0,
                    ) { current ->
                        if (current == 0) {
                            EditorPage(
                                title = "Choose option",
                                onCancel = { open = false },
                                cancelText = "Cancel",
                            ) {
                                Button(onClick = { page = 1 }) { Text("Open child") }
                                Text("Option A")
                                Text("Option B")
                            }
                        } else {
                            EditorPage(
                                title = "Child form",
                                isChild = true,
                                onCancel = { page = 0 },
                                onConfirm = { open = false },
                                cancelText = "Cancel",
                                confirmText = "Save",
                            ) {
                                Text("Field A")
                                Text("Field B")
                            }
                        }
                    }
                } else {
                    Text("Closed")
                }
            }
        }

        val backDesc = composeRule.activity.getString(R.string.back)
        composeRule.onNodeWithText("Choose option").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()

        composeRule.onNodeWithText("Open child").performClick()
        composeRule.onNodeWithText("Child form").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        composeRule.onNodeWithText("Child form").assertIsDisplayed()
        composeRule.onNodeWithText("Closed").assertDoesNotExist()

        composeRule.onNodeWithContentDescription(backDesc).performClick()
        composeRule.onNodeWithText("Choose option").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        composeRule.onNodeWithText("Closed").assertIsDisplayed()
    }

    @Test
    fun editingRootBlocksSwipeDownToDismiss() {
        var open by mutableStateOf(true)
        composeRule.setContent {
            MaterialExpressiveTheme {
                if (open) {
                    EditorSheet(
                        page = 0,
                        onDismiss = { open = false },
                    ) {
                        EditorPage(
                            title = "Editing",
                            onCancel = { open = false },
                            onConfirm = { open = false },
                            cancelText = "Cancel",
                            confirmText = "Save",
                        ) {
                            Text("Draft line 1")
                            Text("Draft line 2")
                            Text("Draft line 3")
                        }
                    }
                } else {
                    Text("Closed")
                }
            }
        }

        composeRule.onNodeWithText("Editing").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertDoesNotExist()
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.1f, endY = bottom)
        }
        composeRule.onNodeWithText("Editing").assertIsDisplayed()
        composeRule.onNodeWithText("Closed").assertDoesNotExist()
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
                    swipeToDismiss = page == 0,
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
        val initialShortBounds = composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).getUnclippedBoundsInRoot()
        val initialShortHeight = initialShortBounds.bottom - initialShortBounds.top

        composeRule.onNodeWithText("Open long").performClick()
        composeRule.onNodeWithText("Long child").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertDoesNotExist()
        val longBounds = composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).getUnclippedBoundsInRoot()
        val longHeight = longBounds.bottom - longBounds.top

        assertTrue("Expected positive window height, was $windowHeight", windowHeight > 0.dp)
        assertTrue(
            "Long child ($longHeight) should grow substantially taller than short root ($initialShortHeight)",
            longHeight > initialShortHeight + 120.dp,
        )
        assertTrue(
            "Long child ($longHeight) should stay capped at ~92% of window ($windowHeight)",
            longHeight <= windowHeight * 0.92f + 1.dp,
        )

        composeRule.onNodeWithText("Item 79").performScrollTo().assertIsDisplayed()
        composeRule.onNodeWithText("Long child").assertIsDisplayed()
        composeRule.onNodeWithText("Cancel").performClick()

        composeRule.onNodeWithText("Short root").assertIsDisplayed()
        composeRule.onNodeWithTag(EDITOR_SHEET_DRAG_HANDLE_TAG).assertIsDisplayed()
        val restoredShortBounds = composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).getUnclippedBoundsInRoot()
        val restoredShortHeight = restoredShortBounds.bottom - restoredShortBounds.top

        assertTrue(
            "Restored short height ($restoredShortHeight) should shrink back from long height ($longHeight)",
            restoredShortHeight < longHeight - 120.dp,
        )
        assertTrue(
            "Restored short height ($restoredShortHeight) should match initial ($initialShortHeight)",
            abs((restoredShortHeight - initialShortHeight).value) <= 2f,
        )
    }
}
