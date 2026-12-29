package me.rerere.rikkahub.ui.components.ui

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isOn
import androidx.compose.ui.test.isSelected
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.ui.R
import me.rerere.ui.components.Select
import me.rerere.ui.components.SelectTextField
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SelectPopupTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun selectedRowUsesOnPrimaryContainerAcrossThemes() {
        val scheme = mutableStateOf(lightColorScheme())
        var selectedIconColor = Color.Unspecified
        rule.setContent {
            MaterialExpressiveTheme(colorScheme = scheme.value) {
                Select(
                    options = listOf("A", "B"),
                    selectedOption = "A",
                    // Only the popup exposes optionLeading, so the anchor cannot affect the sample.
                    optionLeading = { option ->
                        val color = LocalContentColor.current
                        if (option == "A") SideEffect { selectedIconColor = color }
                    },
                    onOptionSelected = {},
                )
            }
        }
        rule.onNodeWithText("A").performClick()
        for (theme in listOf(scheme.value, darkColorScheme())) {
            rule.runOnIdle { scheme.value = theme }
            rule.onNode(isSelected() or isOn()).assertIsDisplayed()
            rule.runOnIdle { assertEquals(theme.onPrimaryContainer, selectedIconColor) }
        }
    }

    @Test
    fun bottomFieldSelectsByStoredIdAndScrollsToLastOption() {
        val options = List(40) { "id-$it" to "Voice $it" }
        val calls = mutableListOf<String>()
        rule.setContent {
            MaterialExpressiveTheme {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
                    SelectTextField(
                        value = "id-1",
                        options = options,
                        onOptionSelected = { calls.add(it.first) },
                        optionValue = { it.first },
                        optionToString = { it.second },
                    )
                }
            }
        }
        rule.onNodeWithContentDescription(rule.activity.getString(R.string.select_toggle_options)).performClick()
        rule.onNodeWithText("Voice 1").assert(isSelected() or isOn())
        rule.onNodeWithText("Voice 39").performScrollTo().assertIsDisplayed().performClick()
        rule.onNodeWithText("Voice 1").assertDoesNotExist()
        rule.runOnIdle { assertEquals(listOf("id-39"), calls) }
    }

    @Test
    fun nullableSelectionCanChangeFromDefault() {
        val calls = mutableListOf<String?>()
        rule.setContent {
            MaterialExpressiveTheme {
                Select(
                    options = listOf(null, "A", "B"),
                    selectedOption = null,
                    optionToString = { it ?: "Default" },
                    onOptionSelected = { calls.add(it) },
                )
            }
        }
        rule.onNodeWithText("Default").performClick()
        rule.onNodeWithText("B").assertIsDisplayed().performClick()
        rule.onNodeWithText("A").assertDoesNotExist()
        rule.runOnIdle { assertEquals(listOf("B"), calls) }
    }
}
