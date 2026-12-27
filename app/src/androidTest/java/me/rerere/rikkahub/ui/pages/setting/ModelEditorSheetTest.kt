package me.rerere.rikkahub.ui.pages.setting

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.unit.Density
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
class ModelEditorSheetTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun largeTextKeepsSelectedTabInViewAfterSwipe() {
        val model = Model(modelId = "test", displayName = "Test")
        val provider = ProviderSetting.OpenAI(name = "Test")
        rule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 1.65f)) {
                    ModelEditorSheet(model, isEdit = true, parentProvider = provider, onDismiss = {}) {}
                }
            }
        }
        val pager = rule.onNode(hasScrollToIndexAction())
        repeat(2) { pager.performTouchInput { swipeLeft() } }
        val label = rule.activity.getString(R.string.setting_page_built_in_tools)
        val tab = rule.onNode(hasText(label) and isOn()).assertIsDisplayed().fetchSemanticsNode()
        assertTrue("Selected tab is clipped", tab.boundsInRoot.width >= tab.size.width - 1f)
    }

    @Test
    fun swipeThroughAllTabsAndSubmitDraft() {
        val initial = Model(modelId = "", displayName = "")
        val provider = ProviderSetting.OpenAI(name = "Test Provider")
        var saved: Model? = null
        rule.setContent {
            MaterialExpressiveTheme {
                ModelEditorSheet(initial, isEdit = false, parentProvider = provider, onDismiss = {}) {
                    saved = it
                }
            }
        }
        rule.onAllNodes(hasSetTextAction()).onFirst().performTextReplacement("test-model")
        val pager = rule.onNode(hasScrollToIndexAction())
        val advanced = rule.onNodeWithText(rule.activity.getString(R.string.setting_provider_page_provider_override))
        pager.performTouchInput { swipeLeft() }
        advanced.assertIsDisplayed()
        pager.performTouchInput { swipeLeft() }
        rule.onNodeWithText(rule.activity.getString(R.string.setting_page_built_in_tools_desc)).assertIsDisplayed()
        pager.performTouchInput { swipeRight() }
        advanced.assertIsDisplayed()
        pager.performTouchInput { swipeRight() }
        rule.onNodeWithText(rule.activity.getString(R.string.setting_provider_page_model_id)).assertIsDisplayed()
        rule.onNodeWithText(rule.activity.getString(R.string.setting_provider_page_add)).performClick()
        rule.runOnIdle { assertEquals("test-model", saved?.modelId) }
    }
}
