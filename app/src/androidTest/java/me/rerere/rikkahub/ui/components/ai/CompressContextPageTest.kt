package me.rerere.rikkahub.ui.components.ai

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.components.ui.GuardedModalBottomSheet
import me.rerere.rikkahub.ui.components.ui.LocalSheetDismissRequest
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class CompressContextPageTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val draft = CompressContextDraft("original")
    private val active = mutableStateOf<CompressContextDraft?>(draft)
    private var backCount = 0
    private val submissions = mutableListOf<Pair<String, Int>>()

    private fun button(id: Int) = rule.onNodeWithText(rule.activity.getString(id))

    private fun showPage() {
        rule.setContent {
            MaterialExpressiveTheme {
                GuardedModalBottomSheet(
                    onDismiss = { error("Unexpected root dismiss") },
                    onBack = {
                        backCount++
                        active.value = null
                    },
                    hasUnsavedChanges = active.value?.hasUnsavedChanges == true,
                ) {
                    // 模拟退场的页面仍留在组合中。
                    CompressContextPage(
                        draft = draft,
                        isCurrent = { active.value === draft },
                        onBack = LocalSheetDismissRequest.current,
                        onConfirm = { prompt, keep -> submissions.add(prompt to keep) },
                    )
                }
            }
        }
    }

    @Test
    fun cancelRejectsQueuedConfirmAndBackBeforeRecomposition() {
        showPage()
        val cancel = button(R.string.cancel).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val confirm = button(R.string.confirm).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        rule.runOnIdle {
            cancel()
            confirm()
            cancel()
            assertEquals(1, backCount)
            assertEquals(0, submissions.size)
        }
        button(R.string.confirm).assertIsNotEnabled()
    }

    @Test
    fun discardAndReopenRejectsPreviousDraft() {
        draft.additionalPrompt = "discard"
        showPage()
        button(R.string.cancel).performClick()
        button(R.string.sheet_discard_confirm).performClick()
        button(R.string.confirm).assertIsNotEnabled()
        rule.runOnIdle { active.value = CompressContextDraft("next") }
        button(R.string.confirm).assertIsNotEnabled()
        rule.runOnIdle { assertEquals(1, backCount) }
    }

    @Test
    fun dirtyCancelBlocksQueuedConfirmUntilKeepEditingThenAllowsOneSubmit() {
        draft.additionalPrompt = "edited"
        draft.keepRecentText = "3"
        showPage()
        val cancel = button(R.string.cancel).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        val queuedConfirm = button(R.string.confirm).fetchSemanticsNode().config[SemanticsActions.OnClick].action!!
        rule.runOnIdle {
            cancel()
            queuedConfirm()
            assertEquals(0, submissions.size)
        }
        button(R.string.confirm).assertIsNotEnabled()
        button(R.string.sheet_keep_editing).performClick()
        val node = button(R.string.confirm).assertIsEnabled().fetchSemanticsNode()
        val confirm = node.config[SemanticsActions.OnClick].action!!
        rule.runOnIdle {
            confirm()
            confirm()
            assertEquals(listOf("edited" to 3), submissions)
            assertEquals(0, backCount)
        }
    }
}
