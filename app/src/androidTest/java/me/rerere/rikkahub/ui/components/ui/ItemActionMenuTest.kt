package me.rerere.rikkahub.ui.components.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.hugeicons.HugeIcons
import me.rerere.hugeicons.stroke.Copy01
import me.rerere.hugeicons.stroke.Delete01
import me.rerere.hugeicons.stroke.Share03
import me.rerere.rikkahub.R
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ItemActionMenuTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun disabledActionKeepsMenuOpenAndEnabledActionsRunOnceThenDismiss() {
        val calls = mutableListOf<String>()
        showMenu(
            ItemAction("Copy", HugeIcons.Copy01) { calls.add("Copy") },
            ItemAction("Share", HugeIcons.Share03, enabled = false) { calls.add("Share") },
            ItemAction("Delete", HugeIcons.Delete01, destructive = true) { calls.add("Delete") },
        )

        openMenu()
        composeRule.onNodeWithText("Share").assertIsDisplayed().assertIsNotEnabled().performTouchInput { click() }
        composeRule.runOnIdle { assertEquals(emptyList<String>(), calls) }
        composeRule.onNodeWithText("Copy").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Delete").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(listOf("Copy"), calls) }

        openMenu()
        composeRule.onNodeWithText("Delete").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Copy").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(listOf("Copy", "Delete"), calls) }
    }

    @Test
    fun longMenuScrollsToTheLastGroup() {
        var deletions = 0
        val items = List(32) { ItemAction("Action $it", HugeIcons.Copy01) {} }
        showMenu(*items.toTypedArray(), ItemAction("Delete", HugeIcons.Delete01, destructive = true) { deletions++ })
        openMenu()
        composeRule.onNodeWithText("Delete").performScrollTo().assertIsDisplayed().performClick()
        composeRule.runOnIdle { assertEquals(1, deletions) }
    }

    @Test
    fun singleDestructiveActionOpensRunsOnceAndDismisses() {
        var deletions = 0
        showMenu(ItemAction("Delete", HugeIcons.Delete01, destructive = true) { deletions++ })

        openMenu()
        composeRule.onNodeWithText("Delete").assertIsDisplayed().performClick()
        composeRule.onNodeWithText("Delete").assertDoesNotExist()
        composeRule.runOnIdle { assertEquals(1, deletions) }
    }

    private fun showMenu(vararg actions: ItemAction) {
        composeRule.setContent {
            MaterialExpressiveTheme { ItemActionMenu(actions.toList()) }
        }
    }

    private fun openMenu() {
        composeRule.onNodeWithContentDescription(composeRule.activity.getString(R.string.more_options)).performClick()
    }
}
