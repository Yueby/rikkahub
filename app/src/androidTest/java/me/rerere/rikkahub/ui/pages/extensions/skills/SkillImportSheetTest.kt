package me.rerere.rikkahub.ui.pages.extensions.skills

import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import me.rerere.rikkahub.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(AndroidJUnit4::class)
class SkillImportSheetTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    class SubmissionOwner : ViewModel() {
        internal lateinit var submission: SkillSubmission
    }

    // After recreation the sheet has focus in its own window, not the Activity's decor view.
    private fun pressBackInSheet() {
        compose.waitForIdle()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.waitForIdle()
    }

    private fun mountSheet(onDismiss: () -> Unit, onMessage: (String) -> Unit = {}) {
        compose.activityRule.scenario.onActivity { activity ->
            val owner = ViewModelProvider(activity)[SubmissionOwner::class.java]
            activity.setContent {
                MaterialExpressiveTheme {
                    SkillImportSheet(
                        submission = owner.submission,
                        onMessage = onMessage,
                        onDismiss = onDismiss,
                        onImportFromFile = { error("Unexpected file import") },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private fun submission(
        save: (String, String) -> Unit = { _, _ -> error("Unexpected manual save") },
        download: (String) -> String = { error("Unexpected import") },
    ): SkillSubmission {
        lateinit var state: SkillSubmission
        compose.activityRule.scenario.onActivity { activity ->
            val owner = ViewModelProvider(activity)[SubmissionOwner::class.java]
            state = SkillSubmission(activity.application, owner.viewModelScope, save, download)
            owner.submission = state
        }
        return state
    }

    @Test
    fun cancelAllowsKeepingOrDiscardingOnlyTheOpenForm() {
        submission()
        mountSheet(onDismiss = { error("The source list should stay open") })
        val cancel = compose.activity.getString(R.string.cancel)
        val discardTitle = compose.activity.getString(R.string.sheet_discard_title)
        val draft = "discard-this-draft"
        for (source in listOf(R.string.skills_page_import_from_github, R.string.skills_page_add_manually)) {
            val label = compose.activity.getString(source)
            compose.onAllNodesWithText(cancel).assertCountEquals(0)
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).performTextInput(draft)
            compose.onNodeWithText(cancel).performClick()
            compose.onNodeWithText(discardTitle).assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.sheet_keep_editing)).performClick()
            compose.onNodeWithText(draft).assertIsDisplayed()

            compose.onNodeWithContentDescription(compose.activity.getString(R.string.back)).performClick()
            compose.onNodeWithText(discardTitle).assertIsDisplayed()
            compose.onNodeWithText(compose.activity.getString(R.string.sheet_discard_confirm)).performClick()
            compose.onNodeWithText(label).performScrollTo().performClick()
            compose.onNode(hasSetTextAction()).assertIsDisplayed()
            compose.onAllNodesWithText(draft, substring = true).assertCountEquals(0)

            compose.onNode(hasSetTextAction()).performTextInput(draft)
            compose.onNode(hasSetTextAction()).performTextClearance()
            compose.onNodeWithContentDescription(compose.activity.getString(R.string.back)).performClick()
            compose.onAllNodesWithText(discardTitle).assertCountEquals(0)
        }
        compose.onNodeWithText(compose.activity.getString(R.string.skills_page_add_title)).assertIsDisplayed()
    }

    @Test
    fun githubImportBlocksDismissUntilCompletionAndAllowsRetry() {
        val url = "https://github.com/example/skill"
        var dismissals = 0
        val messages = mutableListOf<String>()
        val requests = AtomicInteger()
        val release = CountDownLatch(1)
        val state = submission(download = { input ->
            assertEquals(url, input)
            if (requests.incrementAndGet() == 1) {
                check(release.await(30, TimeUnit.SECONDS))
                error("Retry import")
            }
            "skill"
        })
        mountSheet(onDismiss = { error("Stale sheet dismissed") })

        fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        text(R.string.skills_page_import_from_github).performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput(url)
        compose.onNode(hasSetTextAction()).performImeAction()
        compose.waitUntil(5_000) { requests.get() == 1 }
        compose.activityRule.scenario.recreate()
        mountSheet({ dismissals++ }, { messages.add(it) })
        text(R.string.cancel).assertIsNotEnabled()
        compose.onNodeWithContentDescription(compose.activity.getString(R.string.back)).assertIsNotEnabled()
        text(R.string.skills_page_import_confirm).assertIsNotEnabled()
        pressBackInSheet()
        text(R.string.skills_page_downloading).assertIsDisplayed()
        compose.runOnIdle {
            assertEquals(0, dismissals)
            state.importGitHub(url)
            release.countDown()
        }
        compose.waitUntil(5_000) { !state.busy }
        text(R.string.cancel).assertIsEnabled()
        compose.onNodeWithText("Retry import", substring = true).performScrollTo().assertIsDisplayed()
        text(R.string.skills_page_import_confirm).assertIsEnabled().performClick()
        compose.waitUntil(5_000) { !state.busy }
        compose.runOnIdle {
            assertEquals(2, requests.get())
            assertEquals(2, messages.size)
            assertEquals(1, dismissals)
        }
    }

    @Test
    fun manualSaveRetainsLockAndDeliversSuccessOnceWhenNoSheetWasMounted() {
        val content = "---\nname: sample\ndescription: test\n---\nbody"
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        var dismissals = 0
        val state = submission(save = { name, submitted ->
            assertEquals("sample", name)
            assertEquals(content, submitted)
            requests.incrementAndGet()
            check(release.await(30, TimeUnit.SECONDS))
        })
        mountSheet(onDismiss = { error("Stale sheet dismissed") })
        fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))
        text(R.string.skills_page_add_manually).performScrollTo().performClick()
        compose.onNode(hasSetTextAction()).performTextInput(content)
        text(R.string.skills_page_save).performClick()
        compose.waitUntil(5_000) { requests.get() == 1 }
        compose.activityRule.scenario.recreate()
        mountSheet(onDismiss = { error("Save still running") })
        text(R.string.cancel).assertIsNotEnabled()
        text(R.string.skills_page_save).assertIsNotEnabled()
        pressBackInSheet()
        text(R.string.skills_page_save).assertIsNotEnabled()
        compose.runOnIdle { state.saveManual("sample", content) }
        compose.activityRule.scenario.recreate()
        release.countDown()
        compose.waitUntil(5_000) { state.result != null }
        mountSheet(onDismiss = { dismissals++ })
        compose.waitUntil(5_000) { !state.busy }
        compose.activityRule.scenario.recreate()
        mountSheet(onDismiss = { dismissals++ })
        compose.runOnIdle {
            assertEquals(1, requests.get())
            assertEquals(1, dismissals)
        }
    }
}
