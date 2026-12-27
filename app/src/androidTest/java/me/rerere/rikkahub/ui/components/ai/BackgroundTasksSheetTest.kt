package me.rerere.rikkahub.ui.components.ai

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.service.BackgroundShellStatus
import me.rerere.rikkahub.service.BackgroundShellTask
import me.rerere.rikkahub.ui.components.ui.EDITOR_SHEET_CONTAINER_TAG
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.Navigator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class BackgroundTasksSheetTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    private val task = BackgroundShellTask(
        id = "task-one",
        conversationId = Uuid.random(),
        workspaceId = "test",
        command = "echo first",
        logPath = "test.log",
        startedAt = System.currentTimeMillis(),
    )
    private var tasks by mutableStateOf(listOf(task))
    private val stops = mutableListOf<String>()

    private fun show() {
        val settings = Settings()
        rule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalSettings provides settings,
                    LocalNavController provides Navigator(mutableListOf()),
                ) {
                    BackgroundTasksSheet(
                        tasks = tasks,
                        onStop = { stops.add(it) },
                        onDismiss = { error("Child navigation dismissed the sheet") },
                    )
                }
            }
        }
    }

    private fun text(id: Int) = rule.onNodeWithText(rule.activity.getString(id))

    private fun SemanticsNodeInteraction.height() = getUnclippedBoundsInRoot().let { it.bottom - it.top }

    private fun back() {
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.back)).performClick()
        text(R.string.background_tasks_title).assertIsDisplayed()
    }

    @Test
    fun detailTracksStatusAndReturnsToScrolledList() {
        tasks = listOf(task) + List(30) { task.copy(id = "other-$it", command = "echo $it") }
        show()
        rule.onNodeWithText(task.command).performScrollTo().performClick()
        rule.onNodeWithText(task.id).assertIsDisplayed()
        text(R.string.background_tasks_no_output_yet).assertIsDisplayed()
        text(R.string.stop).performClick()
        rule.runOnIdle {
            assertEquals(listOf(task.id), stops)
            tasks = listOf(task.copy(status = BackgroundShellStatus.KILLED)) + tasks.drop(1)
        }
        text(R.string.stop).assertDoesNotExist()
        text(R.string.background_tasks_no_output).assertIsDisplayed()
        back()
        rule.onNodeWithText(task.command).assertIsDisplayed().performClick()
        rule.onNodeWithText(task.id).assertIsDisplayed()
        rule.runOnIdle { tasks = emptyList() }
        text(R.string.background_tasks_empty).assertIsDisplayed()
        rule.runOnIdle { tasks = listOf(task) }
        text(R.string.background_tasks_title).assertIsDisplayed()
        rule.onNodeWithText(task.id).assertDoesNotExist()
    }

    @Test
    fun shortContentWrapsAndLongCommandLeavesLogVisible() {
        show()
        val sheet = rule.onNodeWithTag(EDITOR_SHEET_CONTAINER_TAG)
        val listHeight = sheet.height()
        rule.onNodeWithText(task.command).performClick()
        text(R.string.background_tasks_no_output_yet).assertIsDisplayed()
        val shortHeight = sheet.height()
        assertTrue(listHeight < shortHeight)
        rule.runOnIdle { tasks = listOf(task.copy(command = "echo test\n".repeat(200))) }
        val command = rule.onNode(
            SemanticsMatcher.keyIsDefined(SemanticsProperties.VerticalScrollAxisRange) and
                hasAnyDescendant(hasText("bash")),
            useUnmergedTree = true,
        )
        val longHeight = sheet.height()
        assertTrue(shortHeight < longHeight)
        assertTrue(command.height() <= longHeight * 0.5f)
        val range = command.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        rule.runOnIdle { assertTrue(range.maxValue() > 0f) }
        text(R.string.background_tasks_no_output_yet).assertIsDisplayed()
        back()
    }
}
