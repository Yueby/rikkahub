package me.rerere.rikkahub.ui.pages.setting

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.isOff
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ProviderModelRowsTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun catalogButtonsUseLocalIdentityAndBatchOnlyFilteredModels() {
        val local = Model(modelId = "alpha", displayName = "My custom alias")
        val remote = Model(modelId = "alpha", displayName = "Remote name")
        val other = Model(modelId = "beta", displayName = "Other")
        val catalog = RemoteModels(models = listOf(remote, other))
        val removed = mutableListOf<Model>()
        val added = mutableListOf<Model>()
        val batchAdded = mutableListOf<Model>()
        val batchRemoved = mutableListOf<Model>()
        rule.setContent {
            MaterialExpressiveTheme {
                ModelPicker(
                    remoteModels = catalog,
                    onRefresh = {},
                    selectedModels = listOf(local),
                    onModelSelected = { added.add(it) },
                    onModelDeselected = { removed.add(it) },
                    onAllModelSelected = { batchAdded.addAll(it) },
                    onAllModelDeselected = { batchRemoved.addAll(it) },
                )
            }
        }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.setting_provider_page_avaliable_models))
            .performClick()
        val search = rule.onNode(hasSetTextAction())
        search.performTextReplacement("alp")
        rule.onNodeWithText("beta").assertDoesNotExist()
        rule.onNodeWithText("alpha").assertIsDisplayed().performTouchInput { click() }
        rule.runOnIdle { assertTrue(removed.isEmpty()) }
        rule.onNode(isOn()).performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.setting_provider_page_deselect_models)).performClick()
        search.performTextReplacement("bet")
        rule.onNode(isOff()).performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.setting_provider_page_select_all, 1)).performClick()
        search.performTextReplacement("missing")
        rule.onNodeWithText(rule.activity.getString(R.string.search_page_no_results)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.setting_provider_page_select_all, 0)).assertIsNotEnabled()
        rule.runOnIdle {
            assertEquals(listOf(local), removed)
            assertEquals(listOf(other), added)
            assertEquals(listOf(remote), batchRemoved)
            assertEquals(listOf(other), batchAdded)
        }
    }

    @Test
    fun managementRowKeepsWarningAndSeparatesMenuFromEditor() {
        val model = Model(modelId = "alpha", displayName = "Local alias")
        val provider = ProviderSetting.OpenAI(models = listOf(model))
        rule.setContent {
            MaterialExpressiveTheme {
                ModelCard(
                    model = model,
                    index = 0,
                    count = 1,
                    missingFromCatalog = true,
                    parentProvider = provider,
                    onDelete = { error("Delete requires confirmation") },
                    onEdit = { error("Edit requires confirmation") },
                )
            }
        }
        val edit = rule.onNodeWithText(rule.activity.getString(R.string.setting_provider_page_edit_model))
        rule.onNodeWithText(rule.activity.getString(R.string.setting_provider_page_model_unlisted)).assertIsDisplayed()
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.more_options)).performClick()
        edit.assertDoesNotExist()
        rule.onNodeWithText(rule.activity.getString(R.string.delete)).performClick()
        rule.onNodeWithText(rule.activity.getString(R.string.cancel)).performClick()
        rule.onNodeWithText(model.displayName).performClick()
        edit.assertIsDisplayed()
    }
}
