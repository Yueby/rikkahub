package me.rerere.rikkahub.ui.components.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Tag
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class TagsInputTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val tags = listOf("Work", "Home", "Travel").map { Tag(Uuid.random(), it) }
    private val updates = mutableListOf<Pair<List<Uuid>, List<Tag>>>()

    private fun text(id: Int) = rule.onNodeWithText(rule.activity.getString(id))

    private fun open() {
        rule.setContent {
            MaterialExpressiveTheme {
                TagsInput(value = listOf(tags.first().id), tags = tags) { ids, all -> updates.add(ids to all) }
            }
        }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.add)).performClick()
        text(R.string.confirm).assertIsNotEnabled()
    }

    @Test
    fun selectingExistingTagsCanBeDiscardedWithoutWriting() {
        open()
        rule.onNodeWithText("Home").performClick().assertIsSelected()
        text(R.string.cancel).performClick()
        text(R.string.sheet_keep_editing).performClick()
        rule.onNodeWithText("Home").assertIsSelected()
        text(R.string.cancel).performClick()
        text(R.string.sheet_discard_confirm).performClick()
        text(R.string.tag_input_dialog_title).assertDoesNotExist()
        rule.runOnIdle { assertEquals(0, updates.size) }
    }

    @Test
    fun existingOnlyTogglesAndConfirmsOnce() {
        open()
        rule.onNodeWithText("Home").performClick().performClick().assertIsNotSelected()
        text(R.string.confirm).assertIsNotEnabled()
        rule.onNodeWithText("Home").performClick()
        rule.onNodeWithText("Travel").performClick()
        val submit = text(R.string.confirm).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        rule.runOnIdle {
            assertEquals(0, updates.size)
            submit()
            submit()
            assertEquals(tags.map { it.id } to tags, updates.single())
        }
    }

    @Test
    fun duplicateBlocksEntireDraftAndTogglingKeepsNewName() {
        open()
        val field = rule.onNode(hasSetTextAction())
        field.performTextReplacement("  woRK ")
        rule.onNodeWithText("Home").performScrollTo().performClick()
        text(R.string.confirm).performClick()
        text(R.string.tag_input_dialog_tag_exists).performScrollTo().assertIsDisplayed()
        rule.runOnIdle { assertEquals(0, updates.size) }
        field.performTextReplacement("  Music ")
        rule.onNodeWithText("Travel").performScrollTo().performClick()
        text(R.string.confirm).performClick()
        rule.runOnIdle {
            val (ids, all) = updates.single()
            assertEquals(tags.map { it.name } + "Music", all.map { it.name })
            assertEquals(all.map { it.id }, ids)
        }
    }

    @Test
    fun newNameAloneCanBeConfirmed() {
        open()
        rule.onNode(hasSetTextAction()).performTextReplacement("Music")
        text(R.string.confirm).performClick()
        rule.runOnIdle {
            val (ids, all) = updates.single()
            assertEquals("Music", all.last().name)
            assertEquals(listOf(tags.first().id, all.last().id), ids)
        }
    }
}
