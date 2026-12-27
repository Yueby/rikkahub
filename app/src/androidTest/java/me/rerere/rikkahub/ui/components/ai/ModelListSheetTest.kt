package me.rerere.rikkahub.ui.components.ai

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOn
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextReplacement
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ModelAbility
import me.rerere.ai.provider.ModelType
import me.rerere.ai.provider.ProviderSetting
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.Navigator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ModelListSheetTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun firstModelIsBelowProviderHeader() = checkInitialSelection(0)

    @Test
    fun selectedModelFarDownTheListIsBelowProviderHeader() = checkInitialSelection(18)

    @Test
    fun shortLastGroupStaysSelectedAndSearchHidesEmptyGroups() {
        val first = ProviderSetting.OpenAI(
            name = "First",
            models = List(20) { Model(modelId = "first-$it", displayName = "First $it") },
        )
        val last = ProviderSetting.OpenAI(
            name = "Last",
            models = listOf(Model(modelId = "other", displayName = "Other model")),
        )
        showList(listOf(first, last), first.models.first()) {}
        val shortcut = rule.onAllNodesWithText(last.name).onLast()
        shortcut.performClick()
        rule.onNodeWithText("Other model").assertIsDisplayed()
        shortcut.assertIsOn()
        val search = rule.onNode(hasSetTextAction())
        search.performTextReplacement("first-12")
        rule.onNodeWithText("First 12").assertIsDisplayed()
        rule.onNodeWithText(last.name).assertDoesNotExist()
        search.performTextReplacement("no-matches")
        rule.onNodeWithText(rule.activity.getString(R.string.search_page_no_results)).assertIsDisplayed()
        search.performTextReplacement("")
        rule.onNodeWithText("First 0").assertIsDisplayed()
    }

    private fun checkInitialSelection(index: Int) {
        val models = List(35) {
            Model(
                modelId = "model-$it",
                displayName = "Model $it",
                abilities = listOf(ModelAbility.TOOL, ModelAbility.REASONING),
            )
        }
        val provider = ProviderSetting.OpenAI(name = "Test Provider", models = models)
        val current = models[index]
        val next = models[index + 1]
        var picked: Model? = null
        showList(listOf(provider), current) { picked = it }
        val row = rule.onNodeWithText(current.displayName).assertIsDisplayed().fetchSemanticsNode()
        // When favorites are present the bottom shortcut has the same label as the pinned header.
        val header = rule.onAllNodesWithText(provider.name, useUnmergedTree = true)
            .fetchSemanticsNodes().minBy { it.boundsInRoot.top }
        assertTrue(
            "Header ${header.boundsInRoot} overlaps selected row ${row.boundsInRoot}",
            header.boundsInRoot.bottom <= row.boundsInRoot.top,
        )
        rule.onNodeWithText(next.displayName).assertIsDisplayed().performClick()
        rule.runOnIdle { assertEquals(next.id, picked?.id) }
    }

    private fun showList(providers: List<ProviderSetting>, current: Model, onSelect: (Model) -> Unit) {
        val state = ModelListState(current.id, providers, ModelType.CHAT).apply { open() }
        val settings = Settings(providers = providers)
        rule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalSettings provides settings,
                    LocalNavController provides Navigator(mutableListOf()),
                ) {
                    ModelListSheet(state, onSelect)
                }
            }
        }
    }
}
