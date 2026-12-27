package me.rerere.rikkahub.ui.components.ui

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.rikkahub.R
import me.rerere.rikkahub.ui.hooks.ExporterState
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExportActionsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun jsonMenuDispatchesCurrentItemDirectlyAndPreventsRepeatWhileBusy() {
        val calls = mutableListOf<Pair<String, Boolean>>()
        val busy = mutableStateOf(false)
        val item = mutableStateOf("first")
        val exporter = ExporterState<String>({ busy.value }) { data, share -> calls.add(data to share) }
        rule.setContent {
            MaterialExpressiveTheme { ItemActionMenu(jsonExportItemActions(item.value, exporter)) }
        }
        val more = rule.onNodeWithContentDescription(rule.activity.getString(R.string.more_options))
        val save = rule.onNodeWithText(rule.activity.getString(R.string.export_save_json))
        val share = rule.onNodeWithText(rule.activity.getString(R.string.export_share_json))
        more.performClick()
        save.assertIsDisplayed().performClick()
        share.assertDoesNotExist()
        rule.runOnIdle {
            assertEquals(listOf("first" to false), calls)
            item.value = "second"
            busy.value = true
        }
        more.performClick()
        save.assertIsNotEnabled()
        share.assertIsNotEnabled()
        rule.runOnIdle { busy.value = false }
        share.assertIsEnabled().performClick()
        save.assertDoesNotExist()
        rule.runOnIdle { assertEquals(listOf("first" to false, "second" to true), calls) }
    }

    @Test
    fun bothSheetButtonsStayDisabledDuringEitherActionAndRecoverAfterwards() {
        val active = mutableStateOf<ExportAction?>(null)
        rule.setContent {
            MaterialExpressiveTheme {
                ExportActionRow(
                    onSave = { active.value = ExportAction.SAVE },
                    onShare = { active.value = ExportAction.SHARE },
                    loadingAction = active.value,
                )
            }
        }
        val save = rule.onNodeWithText(rule.activity.getString(R.string.export_save_file))
        val share = rule.onNodeWithText(rule.activity.getString(R.string.export_share))
        for ((button, action) in listOf(save to ExportAction.SAVE, share to ExportAction.SHARE)) {
            button.assertIsDisplayed().assertIsEnabled().performClick()
            save.assertIsNotEnabled()
            share.assertIsNotEnabled()
            rule.runOnIdle {
                assertEquals(action, active.value)
                active.value = null
            }
        }
        save.assertIsEnabled()
        share.assertIsEnabled()
    }
}
