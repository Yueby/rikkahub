package me.rerere.rikkahub.ui.pages.extensions

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.text.AnnotatedString
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Lorebook
import me.rerere.rikkahub.data.model.PromptInjection
import me.rerere.rikkahub.ui.components.ui.EDITOR_SHEET_CONTAINER_TAG
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LorebookSheetTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun swipingEntryChecksOnlyEntryChangesAndPreservesUnsavedBook() {
        val entry = PromptInjection.RegexInjection(name = "Harbor", keywords = listOf("port"))
        val original = Lorebook(name = "Atlas", entries = listOf(entry))
        var draft by mutableStateOf(original)
        composeRule.setContent {
            MaterialExpressiveTheme {
                LorebookEditSheet(
                    book = draft,
                    onDismiss = { error("Unexpected lorebook dismissal") },
                    onConfirm = { error("Unexpected lorebook save") },
                    onEdit = { draft = it },
                )
            }
        }

        fun text(id: Int) = composeRule.onNodeWithText(composeRule.activity.getString(id))
        fun openEntry() {
            composeRule.onNodeWithText(entry.name).performScrollTo().performClick()
            text(R.string.prompt_page_edit_entry).assertIsDisplayed()
        }

        rename(original.name, "New Atlas")
        openEntry()
        swipeSheet()
        text(R.string.sheet_discard_title).assertDoesNotExist()
        text(R.string.prompt_page_edit_lorebook).assertIsDisplayed()

        openEntry()
        rename(entry.name, "New Harbor")
        swipeSheet()
        text(R.string.sheet_discard_title).assertIsDisplayed()
        text(R.string.sheet_keep_editing).performClick()
        composeRule.onNodeWithText("New Harbor").assertIsDisplayed()

        swipeSheet()
        text(R.string.sheet_discard_confirm).performClick()
        text(R.string.prompt_page_edit_lorebook).assertIsDisplayed()
        composeRule.onNodeWithText(entry.name).performScrollTo().assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(original.copy(name = "New Atlas"), draft) }
        swipeSheet()
        text(R.string.sheet_discard_title).assertIsDisplayed()
    }

    private fun rename(from: String, to: String) {
        // 直接设置字段值，避免软键盘改变下拉手势的起点和距离。
        composeRule.onNodeWithText(from).performSemanticsAction(SemanticsActions.SetText) {
            it(AnnotatedString(to))
        }
    }

    private fun swipeSheet() {
        composeRule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).performTouchInput {
            swipeDown(startY = top + height * 0.03f, endY = bottom, durationMillis = 120)
        }
    }
}
