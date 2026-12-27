package me.rerere.rikkahub.ui.pages

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Typography
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.sp
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.hooks.useEditState
import me.rerere.rikkahub.ui.pages.assistant.AssistantCreationSheet
import me.rerere.rikkahub.ui.pages.setting.McpImportModal
import me.rerere.ui.toast.rememberToasterState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class FormSheetsTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private fun text(id: Int) = composeRule.onNodeWithText(composeRule.activity.getString(id))

    private fun discardWithQueuedSubmit(cancelId: Int, submitId: Int) {
        val submit = text(submitId).assertIsEnabled().fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        text(cancelId).performClick()
        val discard = text(
            R.string.sheet_discard_confirm
        ).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        composeRule.runOnIdle {
            discard()
            submit()
        }
    }

    @Test
    fun discardedAssistantCannotBeSavedDuringExit() {
        val saved = mutableListOf<Assistant>()
        composeRule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(LocalToaster provides rememberToasterState()) {
                    val state = useEditState<Assistant> { saved.add(it) }
                    LaunchedEffect(Unit) { state.open(Assistant()) }
                    AssistantCreationSheet(state) { error("Unexpected assistant import") }
                }
            }
        }
        composeRule.onNode(hasSetTextAction()).performTextReplacement("Atlas")
        discardWithQueuedSubmit(R.string.assistant_page_cancel, R.string.assistant_page_save)
        text(R.string.assistant_page_save).assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(0, saved.size) }
    }

    @Test
    fun discardedMcpConfigCannotBeImportedDuringExit() {
        var dismissals = 0
        var imports = 0
        composeRule.setContent {
            MaterialExpressiveTheme {
                McpImportModal(onDismiss = { dismissals++ }, onImport = { imports++ })
            }
        }
        composeRule.onNode(hasSetTextAction()).performTextReplacement(
            """{"mcpServers":{"Atlas":{"url":"https://example.invalid/mcp"}}}""",
        )
        discardWithQueuedSubmit(R.string.cancel, R.string.setting_mcp_page_import_confirm)
        composeRule.runOnIdle {
            assertEquals(1, dismissals)
            assertEquals(0, imports)
        }
    }

    @Test
    fun largeTextKeepsAssistantSaveVisibleAndSavesEditedName() {
        val initial = Assistant()
        val saved = mutableListOf<Assistant>()
        // 通过主题把大字号传入面板的独立窗口。
        val largeText = TextStyle(fontSize = 26.sp, lineHeight = 34.sp)
        composeRule.setContent {
            MaterialExpressiveTheme(typography = Typography(bodyLarge = largeText, labelLarge = largeText)) {
                CompositionLocalProvider(LocalToaster provides rememberToasterState()) {
                    val state = useEditState<Assistant> { saved.add(it) }
                    LaunchedEffect(Unit) { state.open(initial) }
                    AssistantCreationSheet(state) { error("Unexpected assistant import") }
                }
            }
        }

        val save = text(R.string.assistant_page_save)
        save.assertIsDisplayed()
        composeRule.onNode(hasSetTextAction()).performScrollTo().performTextReplacement("Atlas")
        text(R.string.assistant_importer_import_tavern_json).performScrollTo().assertIsDisplayed()
        save.assertIsDisplayed().assertIsEnabled().performClick()
        save.assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(listOf(initial.copy(name = "Atlas")), saved) }
    }

    @Test
    fun invalidMcpConfigSurvivesCancelAndCanBeCorrectedAfterKeepEditing() {
        val draft = """{"mcpServers":{"Atlas":{}}}"""
        val imports = mutableListOf<List<String>>()
        composeRule.setContent {
            MaterialExpressiveTheme {
                McpImportModal(
                    onDismiss = { error("Unexpected MCP dismissal") },
                    onImport = { configs -> imports.add(configs.map { it.commonOptions.name }) },
                )
            }
        }

        val field = composeRule.onNode(hasSetTextAction())
        val submit = text(R.string.setting_mcp_page_import_confirm)
        val error = text(R.string.setting_mcp_page_import_no_valid_config)
        field.performTextReplacement(draft)
        submit.assertIsDisplayed().performClick()
        error.performScrollTo().assertIsDisplayed()
        composeRule.runOnIdle { assertEquals(0, imports.size) }

        text(R.string.cancel).performClick()
        text(R.string.sheet_discard_title).assertIsDisplayed()
        text(R.string.sheet_keep_editing).performClick()
        text(R.string.sheet_discard_title).assertDoesNotExist()
        composeRule.onNodeWithText(draft).assertIsDisplayed()

        field.performTextReplacement("""{"mcpServers":{"Atlas":{"url":"https://example.invalid/mcp"}}}""")
        error.assertDoesNotExist()
        submit.assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(listOf(listOf("Atlas")), imports) }
    }
}
