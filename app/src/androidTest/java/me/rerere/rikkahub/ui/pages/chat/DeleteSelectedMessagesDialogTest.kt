package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.rikkahub.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DeleteSelectedMessagesDialogTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val confirmations = mutableListOf<Boolean>()
    private var dismissals = 0

    private fun showDialog(hasBranches: Boolean = true, loading: Boolean = false, deleting: Boolean = false) {
        compose.setContent {
            MaterialExpressiveTheme {
                DeleteSelectedMessagesDialog(
                    count = 2,
                    hasBranches = hasBranches,
                    loading = loading,
                    deleting = deleting,
                    onConfirm = { confirmations.add(it) },
                    onDismiss = { dismissals++ },
                )
            }
        }
    }

    private fun text(id: Int) = compose.onNodeWithText(compose.activity.getString(id))

    @Test
    fun noBranchesHidesWholeTurnOptionAndConfirmsFalse() {
        showDialog(hasBranches = false)
        text(R.string.chat_page_delete_selected_whole_turns).assertDoesNotExist()
        text(R.string.delete).performClick()
        compose.runOnIdle { assertEquals(listOf(false), confirmations) }
    }

    @Test
    fun keepsOtherBranchesByDefault() {
        showDialog()
        text(R.string.chat_page_delete_selected_whole_turns).assertIsOff()
        text(R.string.delete).performClick()
        compose.runOnIdle { assertEquals(listOf(false), confirmations) }
    }

    @Test
    fun checkingWholeTurnsConfirmsTrue() {
        showDialog()
        text(R.string.chat_page_delete_selected_whole_turns).performClick().assertIsOn()
        text(R.string.delete).performClick()
        compose.runOnIdle { assertEquals(listOf(true), confirmations) }
    }

    @Test
    fun cancelDismissesWithoutConfirming() {
        showDialog()
        text(R.string.cancel).performClick()
        compose.runOnIdle {
            assertEquals(1, dismissals)
            assertTrue(confirmations.isEmpty())
        }
    }

    @Test
    fun loadingDisablesConfirmationButAllowsCancel() {
        showDialog(loading = true)
        text(R.string.delete).assertIsNotEnabled()
        text(R.string.cancel).assertIsEnabled()
    }

    @Test
    fun deletingDisablesConfirmationCancelAndWholeTurnOption() {
        showDialog(deleting = true)
        text(R.string.delete).assertIsNotEnabled()
        text(R.string.cancel).assertIsNotEnabled()
        text(R.string.chat_page_delete_selected_whole_turns).assertIsNotEnabled()
    }
}
