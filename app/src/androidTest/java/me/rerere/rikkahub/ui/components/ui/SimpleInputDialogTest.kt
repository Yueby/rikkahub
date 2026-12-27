package me.rerere.rikkahub.ui.components.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.hasImeAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performKeyInput
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.pressKey
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.ImeAction
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.ui.components.SimpleInputDialog
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SimpleInputDialogTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun singleLineAutoFocusesAndDoneOnlySubmitsValidInputOnce() {
        var value by mutableStateOf("")
        val submissions = mutableListOf<String>()
        composeRule.setContent {
            MaterialExpressiveTheme {
                SimpleInputDialog(
                    title = "Name",
                    value = value,
                    onValueChange = { value = it },
                    onDismiss = {},
                    onConfirm = { submissions.add(value) },
                    confirmText = "Save",
                    cancelText = "Cancel",
                    confirmEnabled = value.isNotBlank(),
                )
            }
        }

        val field = composeRule.onNode(hasSetTextAction())
        field.assertIsFocused().assert(hasImeAction(ImeAction.Done))
        composeRule.onNodeWithText("Save").assertIsNotEnabled()
        field.performImeAction()
        composeRule.runOnIdle { assertTrue(submissions.isEmpty()) }

        field.performTextInput("Folder")
        composeRule.onNodeWithText("Save").assertIsEnabled()
        field.performImeAction()
        composeRule.runOnIdle { assertEquals(listOf("Folder"), submissions) }
    }

    @Test
    fun immediateDoneUsesLatestValidatedInputAndHonorsCancel() {
        var value by mutableStateOf("old")
        val submissions = mutableListOf<String>()
        composeRule.setContent {
            val name = value.trim()
            SimpleInputDialog(
                title = "Folder",
                value = value,
                onValueChange = { value = it },
                onDismiss = {},
                onConfirm = { submissions.add(name) },
                confirmText = "Save",
                cancelText = "Cancel",
                confirmEnabled = name.isNotEmpty(),
                isError = '/' in name,
            )
        }

        fun inputAndDone(text: String, cancel: Boolean = false) {
            val field = composeRule.onNode(hasSetTextAction()).fetchSemanticsNode().config
            val setText = field[SemanticsActions.SetText].action!!
            val done = field[SemanticsActions.OnImeAction].action!!
            val dismiss = composeRule.onNodeWithText("Cancel").fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
            composeRule.runOnIdle {
                setText(AnnotatedString(text))
                if (cancel) dismiss()
                done()
                done()
            }
            composeRule.waitForIdle()
        }
        inputAndDone("bad/name")
        assertTrue(submissions.isEmpty())
        inputAndDone(" 新文件夹 ")
        assertEquals(listOf("新文件夹"), submissions)
        inputAndDone("已取消", cancel = true)
        assertEquals(listOf("新文件夹"), submissions)
    }

    @Test
    fun multilineEnterInsertsNewlineAndCancelDoesNotSubmit() {
        var value by mutableStateOf("")
        var dismissed = false
        var submissions = 0
        composeRule.setContent {
            MaterialExpressiveTheme {
                SimpleInputDialog(
                    title = "Reason",
                    value = value,
                    onValueChange = { value = it },
                    onDismiss = { dismissed = true },
                    onConfirm = { submissions++ },
                    confirmText = "Confirm",
                    cancelText = "Cancel",
                    minLines = 2,
                    maxLines = 4,
                )
            }
        }

        val field = composeRule.onNode(hasSetTextAction())
        field.performTextInput("First")
        field.performKeyInput { pressKey(Key.Enter) }
        field.performTextInput("Second")
        field.assertTextEquals("First\nSecond")
        composeRule.onNodeWithText("Cancel").performClick()
        composeRule.runOnIdle {
            assertTrue(dismissed)
            assertEquals(0, submissions)
        }
    }
}
