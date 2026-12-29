package me.rerere.rikkahub.ui.components.ai

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import me.rerere.rikkahub.data.ai.tools.ToolApprovalMode
import me.rerere.rikkahub.data.ai.tools.ToolApprovalModeStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ToolApprovalModeSelectorTest {
    @get:Rule
    val rule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun inputIconsUseThemeInkWithoutPersistentButtonFill() {
        val store = ToolApprovalModeStore.forContext(rule.activity)
        val ids = ToolApprovalMode.entries.associateWith { Uuid.random() }
        val schemes = listOf(lightColorScheme(), darkColorScheme())
        try {
            ids.forEach { (mode, id) -> store.setMode(id, mode) }
            rule.setContent {
                Column {
                    schemes.forEachIndexed { index, scheme ->
                        MaterialExpressiveTheme(colorScheme = scheme) {
                            Row(Modifier.background(scheme.surfaceContainer)) {
                                ids.forEach { (mode, id) ->
                                    ToolApprovalModeIconButton(id, Modifier.testTag("$index-$mode"))
                                }
                            }
                        }
                    }
                }
            }
            schemes.forEachIndexed { index, scheme ->
                ids.keys.forEach { mode ->
                    val pixels = rule.onNodeWithTag("$index-$mode").captureToImage().toPixelMap()
                    // Sample inside the old circular fill but outside the 24 dp glyph.
                    assertEquals(scheme.surfaceContainer.toArgb(), pixels[pixels.width / 2, pixels.height / 6].toArgb())
                    val hasTintedStroke = (0 until pixels.height).any { y ->
                        (0 until pixels.width).any { x ->
                            val ink = pixels[x, y]
                            if (mode == ToolApprovalMode.ASK) {
                                ink.toArgb() == scheme.primary.toArgb()
                            } else {
                                val chroma = maxOf(ink.red, ink.green, ink.blue) - minOf(ink.red, ink.green, ink.blue)
                                chroma > 0.05f && abs(ink.green - scheme.surfaceContainer.green) > 0.15f
                            }
                        }
                    }
                    assertTrue("Missing themed stroke for $mode in scheme $index", hasTintedStroke)
                }
            }
        } finally {
            ids.values.forEach { store.setMode(it, ToolApprovalMode.ASK) }
        }
    }

    @Test
    fun bothEntriesShareOneAssistantAndFullAccessNeedsExplicitConfirmation() {
        val assistant = Uuid.random()
        val store = ToolApprovalModeStore.forContext(rule.activity)
        val mode = store.modeFlow(assistant)
        rule.setContent {
            MaterialExpressiveTheme {
                Column {
                    ToolApprovalModeCardGroup(assistant)
                    ToolApprovalModeIconButton(assistant)
                }
            }
        }
        try {
            assertEquals(ToolApprovalMode.ASK, mode.value)
            rule.onNodeWithContentDescription("工具权限，当前为需审批").assertIsDisplayed()
            rule.onNodeWithText("工具权限").performClick()
            rule.onNodeWithText("自动接受编辑").performClick()
            rule.onNodeWithText("自动接受编辑").assertIsDisplayed()
            rule.onNodeWithContentDescription("工具权限，当前为自动接受编辑").performClick()
            rule.onNodeWithText("完全访问").performClick()
            rule.onNodeWithText("取消").performClick()
            assertEquals(ToolApprovalMode.ACCEPT_EDITS, mode.value)
            rule.onNodeWithContentDescription("工具权限，当前为自动接受编辑").performClick()
            rule.onNodeWithText("自动").performClick()
            rule.onNodeWithText("自动").assertIsDisplayed()
            assertEquals(ToolApprovalMode.AUTO, mode.value)
            rule.onNodeWithContentDescription("工具权限，当前为自动").performClick()
            rule.onNodeWithText("完全访问").performClick()
            rule.onNodeWithText("确认开启").performClick()
            rule.onNodeWithText("完全访问").assertIsDisplayed()
            rule.onNodeWithContentDescription("工具权限，当前为完全访问").assertIsDisplayed()
            assertEquals(ToolApprovalMode.FULL, mode.value)
            assertEquals(ToolApprovalMode.ASK, store.modeFlow(Uuid.random()).value)
            rule.onNodeWithContentDescription("工具权限，当前为完全访问").performClick()
            rule.onNodeWithText("需审批").performClick()
            rule.onNodeWithContentDescription("工具权限，当前为需审批").assertIsDisplayed()
            assertEquals(ToolApprovalMode.ASK, mode.value)
        } finally {
            store.setMode(assistant, ToolApprovalMode.ASK)
        }
    }
}
