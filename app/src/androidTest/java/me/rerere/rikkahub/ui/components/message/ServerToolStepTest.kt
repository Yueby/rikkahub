package me.rerere.rikkahub.ui.components.message

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import me.rerere.ai.ui.ServerToolStatus
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.ChainOfThoughtStyle
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.ui.ChainOfThought
import me.rerere.rikkahub.ui.components.ui.EDITOR_SHEET_CONTAINER_TAG
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.utils.JsonInstantPretty
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ServerToolStepTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private var tool by mutableStateOf(
        UIMessagePart.ServerTool(
            toolCallId = "server-call",
            toolName = "remote_search",
            status = ServerToolStatus.COMPLETED,
            metadata = JsonObject(mapOf("private" to JsonPrimitive("hidden metadata"))),
        )
    )
    private var style by mutableStateOf(ChainOfThoughtStyle.CARD)
    private var interactive by mutableStateOf(true)

    private fun show() {
        val settings = Settings()
        rule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalSettings provides settings,
                    LocalNavController provides Navigator(mutableListOf()),
                ) {
                    ChainOfThought(steps = listOf(tool), style = style) {
                        ChatMessageServerToolStep(tool = it, interactive = interactive)
                    }
                }
            }
        }
    }

    private fun title() = rule.activity.getString(R.string.chat_message_tool_call_title)

    private fun assertDetails(input: String, output: String) {
        val copies = rule.onAllNodesWithContentDescription(rule.activity.getString(R.string.code_block_copy))
        copies.assertCountEquals(2)
        for ((index, text) in listOf(input, output).withIndex()) {
            copies[index].assertHasClickAction()
            rule.onNodeWithText(text, useUnmergedTree = true).performScrollTo().assertIsDisplayed()
        }
    }

    @Test
    fun knownServerToolsUseLocalizedActionsWithoutCopyingArbitraryInput() {
        val search = rule.activity.getString(R.string.tool_ui_search_web_default)
        val queries = JsonArray(listOf(JsonPrimitive("松林"), JsonPrimitive("private")))
        tool = tool.copy(toolName = "google_search", input = JsonObject(mapOf("queries" to queries)))
        show()
        rule.onNodeWithText(search).assertIsDisplayed().assertHasClickAction()
        rule.onNodeWithText("松林", useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("private", substring = true, useUnmergedTree = true).assertDoesNotExist()
        tool = tool.copy(toolName = "web_search", input = JsonObject(mapOf("query" to JsonPrimitive("雨声"))))
        rule.onNodeWithText(search, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("雨声", useUnmergedTree = true).assertIsDisplayed()
        tool = tool.copy(input = JsonObject(mapOf("query" to JsonPrimitive("DB_PASSWORD=demo123"))))
        rule.onNodeWithText("demo123", substring = true, useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText(search, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText("DB_PASSWORD=[REDACTED]", useUnmergedTree = true).assertIsDisplayed()
        tool = tool.copy(toolName = "code_interpreter", input = JsonObject(mapOf("query" to JsonPrimitive("private"))))
        rule.onNodeWithText(rule.activity.getString(R.string.tool_ui_code_execution)).assertIsDisplayed()
        rule.onNodeWithText("private", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun completedCardOpensFormattedInputAndVerbatimOutputOnlyOnClick() {
        val input = JsonObject(mapOf("query" to JsonPrimitive("snow")))
        val output = "first line\n  second line"
        tool = tool.copy(toolName = "remote_search_".repeat(30), input = input, output = JsonPrimitive(output))
        show()
        rule.onNodeWithText(title(), useUnmergedTree = true).assertIsDisplayed()
        val nameLayouts = mutableListOf<TextLayoutResult>()
        rule.onNodeWithText(tool.toolName, useUnmergedTree = true).assertIsDisplayed()
            .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(nameLayouts) }
        val nameLayout = nameLayouts.single()
        assertEquals(2, nameLayout.layoutInput.maxLines)
        assertEquals(2, nameLayout.lineCount)
        check(nameLayout.isLineEllipsized(1))
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.media_creation_status_succeeded))
            .assertDoesNotExist()
        rule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).assertDoesNotExist()
        rule.onNodeWithText(JsonInstantPretty.encodeToString(input), useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText(output, useUnmergedTree = true).assertDoesNotExist()
        rule.onNodeWithText(title()).assertHasClickAction().performClick()
        rule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG).assertIsDisplayed()
        val inSheet = hasAnyAncestor(hasTestTag(EDITOR_SHEET_CONTAINER_TAG))
        rule.onNode(hasText(title()) and inSheet, useUnmergedTree = true).assertIsDisplayed()
        rule.onNode(hasText(tool.toolName) and inSheet, useUnmergedTree = true).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.chat_message_usage_input)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.chat_message_tool_call_result)).performScrollTo()
            .assertIsDisplayed()
        assertDetails(JsonInstantPretty.encodeToString(input), output)
        rule.onNodeWithText("hidden metadata", substring = true, useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun failedCardWithBlankNameKeepsFalseAndZero() {
        tool = tool.copy(
            toolName = " ",
            status = ServerToolStatus.FAILED,
            input = JsonPrimitive(false),
            output = JsonPrimitive(0),
        )
        show()
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.error_title_operation)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.chat_message_tool_call_title)).performClick()
        assertDetails("false", "0")
    }

    @Test
    fun emptyDataAndMetadataAloneNeverOfferDetails() {
        show()
        for (empty in listOf(null, JsonNull, JsonPrimitive("  "), JsonObject(emptyMap()), JsonArray(emptyList()))) {
            rule.runOnIdle { tool = tool.copy(input = empty, output = empty) }
            rule.onNodeWithText(title()).assertHasNoClickAction()
        }
        rule.runOnIdle { tool = tool.copy(output = JsonPrimitive("error")) }
        rule.onNodeWithText(title()).assertHasClickAction().performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.chat_message_usage_input)).assertDoesNotExist()
        rule.onAllNodesWithContentDescription(rule.activity.getString(R.string.code_block_copy)).assertCountEquals(1)
    }

    @Test
    fun streamingTextAndExportRowsStayNonInteractive() {
        tool = tool.copy(status = ServerToolStatus.IN_PROGRESS, input = JsonPrimitive(true))
        show()
        val success = rule.activity.getString(R.string.media_creation_status_succeeded)
        rule.onNodeWithText(title()).assertHasNoClickAction()
        rule.onNodeWithContentDescription(success).assertDoesNotExist()
        rule.runOnIdle {
            tool = tool.copy(status = ServerToolStatus.COMPLETED)
            style = ChainOfThoughtStyle.TEXT
        }
        rule.onNodeWithText(title()).assertHasNoClickAction()
        rule.onNodeWithContentDescription(success).assertDoesNotExist()
        rule.runOnIdle {
            style = ChainOfThoughtStyle.CARD
            interactive = false
        }
        rule.onNodeWithText(title()).assertHasNoClickAction()
        rule.onNodeWithContentDescription(success).assertDoesNotExist()
    }
}
