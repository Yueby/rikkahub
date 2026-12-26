package me.rerere.rikkahub.enhancement.cards

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import kotlinx.coroutines.runBlocking
import me.rerere.ai.core.MessageRole
import me.rerere.rikkahub.R
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.ui.components.message.resolveStreamingCardRenderConfig
import me.rerere.rikkahub.ui.components.richtext.MarkdownBlock
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.ui.toast.rememberToasterState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ChatCardBlockLayoutTest {
    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun streamingMarkdownMountsClosedCardWithoutShowingTheHtmlFence() {
        val title = "Streaming preview"
        val html = "<div>Unique streaming card body</div>"
        var content by mutableStateOf("```html\n<!-- title: $title -->\n$html")
        val config = CardRenderConfig(
            enabled = true,
            autoRenderFencedHtml = true,
            allowExternalResources = false,
            maxActiveCards = 1,
            enableInteraction = false,
            enableCommunityCompat = false,
        )

        composeRule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalNavController provides Navigator(mutableListOf()),
                    LocalSettings provides Settings(),
                    LocalToaster provides rememberToasterState(),
                ) {
                    HtmlCardHost(
                        conversationId = "streaming-card",
                        allowExternalResources = false,
                        maxActiveCards = config.maxActiveCards,
                        activeReplyNodeId = "reply",
                    ) {
                        MarkdownBlock(
                            content = content,
                            streaming = true,
                            cardMessageKey = "streaming-card:reply:message:0",
                            cardRenderConfig = resolveStreamingCardRenderConfig(MessageRole.ASSISTANT, true, config),
                        )
                    }
                }
            }
        }

        composeRule.onNodeWithText(title).assertDoesNotExist()
        composeRule.runOnIdle { content += "\n```\nContinued response" }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            findAttachedWebViews(composeRule.activity.window.decorView).any { it.isAttachedToWindow && it.height > 0 }
        }
        composeRule.onNodeWithText(title).assertIsDisplayed()
        composeRule.onNodeWithText(html, substring = true, useUnmergedTree = true).assertDoesNotExist()
        composeRule.onNodeWithText("html", useUnmergedTree = true).assertDoesNotExist()
    }

    @Test
    fun safeCardSlotLayout_collapsesToZeroAndSwapsCleanlyInsideSharedTransitionLayout() {
        var visible by mutableStateOf(true)
        var slotVersion by mutableIntStateOf(0)
        var measuredHeightPx = -1

        composeRule.setContent {
            MaterialExpressiveTheme {
                SharedTransitionLayout {
                    val slotToken = remember(visible, slotVersion) { Any() }
                    SafeCardSlotLayout(
                        visible = visible,
                        slotToken = slotToken,
                        modifier = Modifier
                            .fillMaxWidth()
                            .onSizeChanged { measuredHeightPx = it.height },
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(if (slotVersion % 2 == 0) 180.dp else 96.dp)
                                .testTag("slot_child_$slotVersion"),
                        )
                    }
                }
            }
        }

        composeRule.waitForIdle()
        assertTrue("Expected non-zero expanded height, got $measuredHeightPx", measuredHeightPx > 0)
        composeRule.onNodeWithTag("slot_child_0").assertIsDisplayed()

        composeRule.runOnIdle { slotVersion = 1 }
        composeRule.waitForIdle()
        assertTrue("Expected non-zero swapped height, got $measuredHeightPx", measuredHeightPx > 0)
        composeRule.onNodeWithTag("slot_child_1").assertIsDisplayed()

        composeRule.mainClock.autoAdvance = false
        repeat(6) { iteration ->
            composeRule.runOnUiThread {
                visible = !visible
                if (visible) slotVersion = iteration + 2
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeBy(16)
        }
        composeRule.mainClock.autoAdvance = true

        composeRule.runOnIdle { visible = false }
        composeRule.waitForIdle()
        assertEquals("Collapsed slot must have zero height", 0, measuredHeightPx)

        composeRule.runOnIdle {
            visible = true
            slotVersion = 10
        }
        composeRule.waitForIdle()
        assertTrue("Re-expanded slot must restore height", measuredHeightPx > 0)
        composeRule.onNodeWithTag("slot_child_10").assertIsDisplayed()
    }

    @Test
    fun chatCardBlock_rapidCollapseExpandSourceReloadInSharedTransitionLayout_neverCrashes() {
        val cardTitle = "2026-05-10 Kitchen Status Interactive Card"
        val html = """
            <!doctype html>
            <html>
            <body style="margin:0;padding:12px;font-family:sans-serif;">
              <div id="content" style="height:260px;">
                <button id="grow" onclick="document.getElementById('content').style.height='420px'">Grow</button>
                <p>Interactive card test content</p>
              </div>
            </body>
            </html>
        """.trimIndent()
        val piece = MessagePiece.HtmlCard(
            html = html,
            title = cardTitle,
            collapsedByDefault = false,
        )
        val cardKey = CardKey.of("conv-test:node-1:msg-1:0", 0, html)
        val config = CardRenderConfig(
            enabled = true,
            autoRenderFencedHtml = true,
            maxActiveCards = 2,
            allowExternalResources = false,
            enableInteraction = false,
            enableCommunityCompat = false,
        )
        var cardHeightPx = 0

        composeRule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalNavController provides Navigator(mutableListOf()),
                    LocalSettings provides Settings(),
                ) {
                    SharedTransitionLayout {
                        val listState = rememberLazyListState()
                        HtmlCardHost(
                            conversationId = "conv-test",
                            allowExternalResources = false,
                            maxActiveCards = config.maxActiveCards,
                            listState = listState,
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                item(key = "node-0") {
                                    Text(
                                        text = "Preceding markdown paragraph ".repeat(12),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                }
                                item(key = "node-1") {
                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .onSizeChanged { cardHeightPx = it.height },
                                    ) {
                                        ChatCardBlock(
                                            piece = piece,
                                            cardKey = cardKey,
                                            config = config,
                                            messageDepth = 0,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        composeRule.waitForIdle()
        val expandedHeight = cardHeightPx
        assertTrue("Expected expanded card height > 0, got $expandedHeight", expandedHeight > 0)
        composeRule.onNodeWithText(composeRule.activity.getString(R.string.ex_card_sleeping)).assertDoesNotExist()

        val titleNode = composeRule.onNodeWithText(cardTitle)
        titleNode.performClick()
        composeRule.waitForIdle()
        val collapsedHeight = cardHeightPx
        assertTrue(
            "Collapsed height ($collapsedHeight) should be smaller than expanded height ($expandedHeight)",
            collapsedHeight in 1 until expandedHeight,
        )

        val moreDesc = composeRule.activity.getString(R.string.more_options)
        val sourceLabel = composeRule.activity.getString(R.string.ex_card_view_source)
        val previewLabel = composeRule.activity.getString(R.string.ex_card_return_to_preview)
        val reloadLabel = composeRule.activity.getString(R.string.ex_card_reload)
        val fullscreenLabel = composeRule.activity.getString(R.string.ex_card_fullscreen)
        val closeFullscreenDesc = composeRule.activity.getString(R.string.ex_card_close_fullscreen)

        composeRule.mainClock.autoAdvance = false
        repeat(6) {
            titleNode.performClick()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeBy(32)
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        if (cardHeightPx <= collapsedHeight) {
            titleNode.performClick()
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithContentDescription(moreDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(sourceLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(moreDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(previewLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(moreDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(fullscreenLabel).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(closeFullscreenDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithContentDescription(moreDesc).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(reloadLabel).performClick()
        composeRule.waitForIdle()
        titleNode.performClick()
        composeRule.waitForIdle()
        assertEquals(
            "Card should return to exact collapsed header height",
            collapsedHeight,
            cardHeightPx,
        )
    }

    @Test
    fun retainedCardReattachesWebViewAfterScrollingOffscreenAndBack() {
        val html = """
            <!doctype html>
            <html>
            <body style="margin:0;padding:12px;font-family:sans-serif;">
              <div style="height:180px;">Retained card body</div>
            </body>
            </html>
        """.trimIndent()
        val piece = MessagePiece.HtmlCard(
            html = html,
            title = "Retained Card",
            collapsedByDefault = false,
        )
        val cardKey = CardKey.of("conv-reattach:node-card:msg-1:0", 0, html)
        val config = CardRenderConfig(
            enabled = true,
            autoRenderFencedHtml = true,
            maxActiveCards = 3,
            allowExternalResources = false,
            enableInteraction = false,
            enableCommunityCompat = false,
        )
        lateinit var listState: LazyListState

        composeRule.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalNavController provides Navigator(mutableListOf()),
                    LocalSettings provides Settings(),
                ) {
                    SharedTransitionLayout {
                        listState = rememberLazyListState()
                        HtmlCardHost(
                            conversationId = "conv-reattach",
                            allowExternalResources = false,
                            maxActiveCards = config.maxActiveCards,
                            listState = listState,
                        ) {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier.fillMaxSize(),
                            ) {
                                item(key = "node-card") {
                                    ChatCardBlock(
                                        piece = piece,
                                        cardKey = cardKey,
                                        config = config,
                                        messageDepth = 0,
                                    )
                                }
                                items(count = 12, key = { "filler-$it" }) { idx ->
                                    Box(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(360.dp),
                                    ) {
                                        Text("Filler $idx")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        composeRule.waitUntil(timeoutMillis = 5_000) {
            findAttachedWebViews(composeRule.activity.window.decorView).isNotEmpty()
        }
        val initialWebView = findAttachedWebViews(composeRule.activity.window.decorView).single()

        // Scroll far off-screen so LazyColumn deactivates/releases the card item while pool keeps it active.
        composeRule.runOnIdle {
            runBlocking { listState.scrollToItem(10) }
        }
        composeRule.waitForIdle()

        // Scroll back to the card and verify the retained WebView is re-attached to the window (never blank).
        composeRule.runOnIdle {
            runBlocking { listState.scrollToItem(0) }
        }
        composeRule.waitUntil(timeoutMillis = 5_000) {
            findAttachedWebViews(composeRule.activity.window.decorView).isNotEmpty()
        }
        val reattachedWebView = findAttachedWebViews(composeRule.activity.window.decorView).single()
        assertTrue("Re-attached WebView must be attached to window", reattachedWebView.isAttachedToWindow)
        assertTrue("Re-attached WebView must have non-zero height", reattachedWebView.height > 0)
        assertTrue("Expected retained WebView instance to be reused", reattachedWebView === initialWebView)
    }

    private fun findAttachedWebViews(root: View): List<WebView> {
        val result = mutableListOf<WebView>()
        fun walk(view: View) {
            if (view is WebView) {
                result += view
            } else if (view is ViewGroup) {
                for (index in 0 until view.childCount) {
                    walk(view.getChildAt(index))
                }
            }
        }
        walk(root)
        return result
    }
}
