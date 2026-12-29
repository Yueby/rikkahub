package me.rerere.rikkahub.ui.pages.chat

import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.ComponentActivity
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsNotDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.test.swipeDown
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.core.view.descendants
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.flow.MutableStateFlow
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
import me.rerere.rikkahub.data.datastore.DisplaySetting
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.MessageNode
import me.rerere.rikkahub.ui.context.LocalNavController
import me.rerere.rikkahub.ui.context.LocalSettings
import me.rerere.rikkahub.ui.context.LocalTTSState
import me.rerere.rikkahub.ui.context.LocalToaster
import me.rerere.rikkahub.ui.context.Navigator
import me.rerere.rikkahub.ui.hooks.rememberCustomTtsState
import me.rerere.ui.toast.rememberToasterState
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import kotlin.math.abs
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ChatStreamingRecompositionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun streamingKeepsInlineIndicatorAtBottomAsTextScrollsSmoothly() {
        exerciseStreamFollow(lookahead = false)
    }

    @Test
    fun streamingParagraphsKeepIndicatorAtBottomInSharedTransitionLayout() {
        exerciseStreamFollow(lookahead = true)
    }

    @Test
    fun reopeningChatStaysAtBottomWhenLastHtmlCardGrows() {
        val state = LazyListState()
        loadHistoryAfterEmptyLayout(state, restored = false)
        verifyCardResizes(state)
    }

    @Test
    fun restoredReadingPositionSurvivesAnEmptyLayoutBeforeHistoryArrives() {
        val state = LazyListState(firstVisibleItemIndex = 2, firstVisibleItemScrollOffset = 23)
        loadHistoryAfterEmptyLayout(state, restored = true)
        compose.runOnIdle {
            assertTrue("Lost the restored message", state.firstVisibleItemIndex == 2)
            assertTrue("Lost the restored offset", state.firstVisibleItemScrollOffset == 23)
        }
    }

    private fun loadHistoryAfterEmptyLayout(state: LazyListState, restored: Boolean) {
        val settings = Settings(displaySetting = DisplaySetting(autoRenderFencedHtml = true))
        fun node(text: String) = MessageNode(
            id = Uuid.random(),
            messages = listOf(UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text(text)))),
        )
        val html = "<!-- title: 渡口 -->\n<div id='dock' style='height:80px'>船票</div>"
        val conversation = Conversation(
            assistantId = DEFAULT_ASSISTANT_ID,
            messageNodes = List(10) { node("历史消息 $it") } + node("```html\n$html\n```"),
        )
        val anchor = ChatScrollAnchorState()
        val loaded = mutableStateOf(conversation.copy(messageNodes = emptyList()))
        compose.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalNavController provides remember { Navigator(mutableListOf()) },
                    LocalSettings provides settings,
                    LocalTTSState provides rememberCustomTtsState(),
                    LocalToaster provides rememberToasterState(),
                ) {
                    SharedTransitionLayout(Modifier.fillMaxWidth().height(500.dp)) {
                        var initialized by remember { mutableStateOf(restored) }
                        ChatList(
                            innerPadding = PaddingValues(top = 36.dp, bottom = 64.dp),
                            conversation = loaded.value,
                            initialPositionInitialized = initialized,
                            onInitialPositionInitialized = { initialized = true },
                            state = state,
                            previewListState = rememberLazyListState(),
                            selectionState = rememberChatSelectionState(),
                            scrollAnchor = anchor,
                            loading = false,
                            previewMode = false,
                            onPreviewModeChange = {},
                            settings = settings,
                            hazeState = rememberHazeState(),
                            onDeleteSelected = {},
                        )
                    }
                }
            }
        }
        // Match ChatPage: the bottom spacer is laid out before the stored history arrives.
        compose.runOnIdle {
            if (!restored) {
                assertTrue("Expected an empty list with only the bottom spacer", state.layoutInfo.totalItemsCount == 1)
            }
            loaded.value = conversation
        }
        compose.waitForIdle()
    }

    private fun verifyCardResizes(state: LazyListState) {
        val root = compose.activity.window.decorView as ViewGroup
        fun card() = root.descendants.filterIsInstance<WebView>().singleOrNull { it.isAttachedToWindow }
        compose.waitUntil(10_000) {
            compose.runOnUiThread { card()?.let { it.progress == 100 && it.height > 0 } == true }
        }
        val webView = compose.runOnIdle { requireNotNull(card()) }
        fun grow(height: Int) {
            val before = compose.runOnIdle {
                webView.evaluateJavascript("document.getElementById('dock').style.height = '${height}px'", null)
                webView.height
            }
            compose.waitUntil(5_000) { compose.runOnUiThread { webView.height > before } }
            compose.waitForIdle()
        }
        grow(205)
        compose.runOnIdle { assertTrue("First resize left a gap to the bottom", !state.canScrollForward) }
        grow(320)
        compose.runOnIdle { assertTrue("Second resize lost the card footer", !state.canScrollForward) }
        // Drag in the list gutter so the WebView cannot consume the gesture.
        compose.onNode(hasScrollAction()).performTouchInput {
            swipe(Offset(5f, height * 0.20f), Offset(5f, height * 0.36f), durationMillis = 500)
        }
        val history = compose.runOnIdle {
            assertTrue("Could not scroll to history", state.canScrollForward)
            state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset
        }
        grow(400)
        compose.runOnIdle {
            assertTrue(
                "A later card resize interrupted reading history",
                history == (state.firstVisibleItemIndex to state.firstVisibleItemScrollOffset),
            )
        }
    }

    private fun exerciseStreamFollow(lookahead: Boolean) {
        val message = UIMessage(role = MessageRole.ASSISTANT, parts = listOf(UIMessagePart.Text("开头")))
        val node = MessageNode(id = Uuid.random(), messages = listOf(message))
        val initial = Conversation(assistantId = DEFAULT_ASSISTANT_ID, messageNodes = listOf(node))
        val conversation = mutableStateOf(initial)
        val loading = mutableStateOf(true)
        val settings = Settings()
        val state = LazyListState()
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalNavController provides remember { Navigator(mutableListOf()) },
                    LocalSettings provides settings,
                    LocalTTSState provides rememberCustomTtsState(),
                    LocalToaster provides rememberToasterState(),
                ) {
                    val listContent: @Composable () -> Unit = {
                        ChatList(
                            innerPadding = if (lookahead) {
                                PaddingValues(
                                    top = 36.dp,
                                    bottom = 64.dp
                                )
                            } else {
                                PaddingValues(0.dp)
                            },
                            conversation = conversation.value,
                            state = state,
                            previewListState = rememberLazyListState(),
                            selectionState = rememberChatSelectionState(),
                            scrollAnchor = remember { ChatScrollAnchorState() },
                            loading = loading.value,
                            replyMessageId = message.id,
                            previewMode = false,
                            onPreviewModeChange = {},
                            settings = settings,
                            hazeState = rememberHazeState(),
                            onDeleteSelected = {},
                        )
                    }
                    if (lookahead) {
                        SharedTransitionLayout(Modifier.fillMaxWidth().height(500.dp)) { listContent() }
                    } else {
                        Column(Modifier.fillMaxWidth().height(360.dp)) { listContent() }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(300)
        val indicator = compose.onNodeWithTag("chat_stream_indicator", useUnmergedTree = true)
        fun indicatorBottom(): Float {
            val bounds = indicator.fetchSemanticsNode().boundsInRoot
            assertTrue("Loading indicator disappeared: $bounds", bounds.height > 0)
            return bounds.bottom
        }
        val shortMessageBottom = indicatorBottom()
        fun appendLines(count: Int) = compose.runOnIdle {
            val content = if (lookahead) {
                "开头\n\n" + "江风吹过甲板，轮机员低头看着那张已经泛黄的船票。".repeat(32) +
                    "\n\n“下一班船什么时候来？”\n\n他看了看表，抬起头。".repeat(count - 36)
            } else {
                "开头\n" + "这一行用来模拟一次到达的长文本。\n".repeat(count)
            }
            val text = UIMessagePart.Text(content)
            val updated = node.copy(messages = listOf(message.copy(parts = listOf(text))))
            conversation.value = initial.copy(messageNodes = listOf(updated))
        }
        appendLines(36)
        val intermediate = mutableSetOf<Int>()
        repeat(12) { frame ->
            if (frame == 6) appendLines(44)
            compose.mainClock.advanceTimeByFrame()
            compose.runOnIdle {
                if (state.firstVisibleItemScrollOffset > 0) {
                    intermediate += state.firstVisibleItemScrollOffset
                }
            }
        }
        compose.mainClock.advanceTimeBy(1000)
        val fullMessageBottom = indicatorBottom()
        assertTrue("Short replies must keep the indicator with the text", shortMessageBottom < fullMessageBottom)
        val positions = mutableListOf<Float>()
        val before = compose.runOnIdle { state.firstVisibleItemScrollOffset }
        val offsets = mutableListOf(before)
        val interval = if (lookahead) 18 else 6
        repeat(interval * 4) { frame ->
            if (frame % interval == 0) appendLines(45 + frame / interval)
            compose.mainClock.advanceTimeByFrame()
            positions += indicatorBottom()
            offsets += compose.runOnIdle { state.firstVisibleItemScrollOffset }
        }
        val drift = positions.withIndex().firstOrNull { abs(it.value - fullMessageBottom) > 2f }
        assertTrue("Indicator moved away from $fullMessageBottom during streaming: $drift", drift == null)
        assertTrue("Jumped directly to the bottom: $intermediate", intermediate.size >= 3)
        val rebound = offsets.zipWithNext().firstOrNull { (a, b) -> b < a }
        assertTrue("Text bounced back during streaming: $rebound", rebound == null)
        val after = offsets.last()
        assertTrue("The list must follow new text", after > before)

        val list = compose.onNode(hasScrollAction())
        list.performTouchInput { swipeDown(durationMillis = 550) }
        compose.mainClock.advanceTimeBy(1500)
        indicator.assertIsNotDisplayed()
        val history = compose.runOnIdle { state.firstVisibleItemScrollOffset }
        assertTrue("The user must be able to scroll away", history < after)
        appendLines(49)
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle {
            assertTrue("Streaming interrupted reading history", state.firstVisibleItemScrollOffset == history)
        }
        list.performTouchInput { swipeUp(durationMillis = 150) }
        compose.mainClock.advanceTimeBy(1500)
        assertTrue("Could not resume following", abs(indicatorBottom() - fullMessageBottom) <= 2f)
        appendLines(52)
        compose.mainClock.advanceTimeByFrame()
        compose.runOnIdle { loading.value = false }
        compose.mainClock.advanceTimeBy(1500)
        indicator.assertDoesNotExist()
        compose.runOnIdle {
            assertTrue("Must finish following after the last chunk", !state.canScrollForward)
        }
    }

    @Test
    fun streamingChunksSkipTopBarConversationListAndEarlierChatMessages() {
        val conversationId = Uuid.random()
        val earlierUserNodeId = Uuid.random()
        val earlierAssistantNodeId = Uuid.random()
        val streamingNodeId = Uuid.random()
        val streamingMessageId = Uuid.random()

        val earlierUserNode = MessageNode(
            id = earlierUserNodeId,
            messages = listOf(
                UIMessage(
                    role = MessageRole.USER,
                    parts = listOf(UIMessagePart.Text("Earlier user question")),
                ),
            ),
        )
        val earlierAssistantNode = MessageNode(
            id = earlierAssistantNodeId,
            messages = listOf(
                UIMessage(
                    role = MessageRole.ASSISTANT,
                    parts = listOf(UIMessagePart.Text("Earlier assistant answer")),
                ),
            ),
        )
        val initialStreamingNode = MessageNode(
            id = streamingNodeId,
            messages = listOf(
                UIMessage(
                    id = streamingMessageId,
                    role = MessageRole.ASSISTANT,
                    parts = listOf(UIMessagePart.Text("Chunk 0")),
                ),
            ),
        )

        val initialConversation = Conversation(
            id = conversationId,
            assistantId = DEFAULT_ASSISTANT_ID,
            title = "Streaming Test",
            messageNodes = listOf(earlierUserNode, earlierAssistantNode, initialStreamingNode),
        )
        val conversationState = mutableStateOf(initialConversation)
        val pagingFlow = MutableStateFlow(
            PagingData.from(
                listOf<ConversationListItem>(
                    ConversationListItem.Item(initialConversation),
                ),
            ),
        )
        val settings = Settings()
        val assistant = Assistant(id = DEFAULT_ASSISTANT_ID, name = "Assistant")
        val counts = mutableMapOf<String, Int>()
        val observer: (String) -> Unit = { tag ->
            counts[tag] = (counts[tag] ?: 0) + 1
        }

        // Loading indicators keep requesting frames throughout this test.
        compose.mainClock.autoAdvance = false
        compose.setContent {
            val conversation by conversationState
            val drawerState = rememberDrawerState(initialValue = DrawerValue.Closed)
            val hazeState = rememberHazeState()
            val listState = rememberLazyListState()
            val previewListState = rememberLazyListState()
            val drawerListState = rememberLazyListState()
            val selectionState = rememberChatSelectionState()
            val scrollAnchor = remember { ChatScrollAnchorState() }
            val pagingItems = pagingFlow.collectAsLazyPagingItems()
            var previewMode by remember { mutableStateOf(false) }

            val hasMessages = remember(conversation.messageNodes) {
                conversation.messageNodes.isNotEmpty()
            }
            val branchCount = remember(conversation.messageNodes) {
                conversation.messageNodes.count { it.messages.size > 1 }
            }

            MaterialExpressiveTheme {
                CompositionLocalProvider(
                    LocalNavController provides remember { Navigator(mutableListOf()) },
                    LocalSettings provides settings,
                    LocalTTSState provides rememberCustomTtsState(),
                    LocalToaster provides rememberToasterState(),
                    LocalChatRecompositionObserver provides observer,
                ) {
                    Column(modifier = Modifier.fillMaxSize()) {
                        TopBar(
                            settings = settings,
                            assistant = assistant,
                            chatModel = null,
                            conversationTitle = conversation.title,
                            hasMessages = hasMessages,
                            branchCount = branchCount,
                            drawerState = drawerState,
                            bigScreen = false,
                            onBack = null,
                            hazeState = hazeState,
                            showCapsuleBackground = false,
                            onNewChat = {},
                            onShowOverview = {},
                            onSelectMessages = {},
                            onExport = {},
                            onShowBranchTree = {},
                            onDelete = {},
                            onUpdateTitle = {},
                        )

                        ConversationList(
                            currentConversationId = conversationId,
                            conversations = pagingItems,
                            conversationJobs = emptySet(),
                            listState = drawerListState,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(80.dp),
                        )

                        ChatList(
                            innerPadding = PaddingValues(0.dp),
                            conversation = conversation,
                            state = listState,
                            previewListState = previewListState,
                            selectionState = selectionState,
                            scrollAnchor = scrollAnchor,
                            loading = true,
                            replyMessageId = streamingMessageId,
                            previewMode = previewMode,
                            onPreviewModeChange = { previewMode = it },
                            settings = settings,
                            hazeState = hazeState,
                            onDeleteSelected = {},
                        )
                    }
                }
            }
        }

        compose.mainClock.advanceTimeBy(500)
        compose.waitForIdle()
        val topBarBefore = counts["TopBar"] ?: 0
        val conversationListBefore = counts["ConversationList"] ?: 0
        val earlierUserBefore = counts["ChatMessage:$earlierUserNodeId"] ?: 0
        val earlierAssistantBefore = counts["ChatMessage:$earlierAssistantNodeId"] ?: 0
        val streamingBefore = counts["ChatMessage:$streamingNodeId"] ?: 0

        assertTrue("TopBar should compose initially", topBarBefore >= 1)
        assertTrue("ConversationList should compose initially", conversationListBefore >= 1)
        assertTrue("Earlier user message should compose initially", earlierUserBefore >= 1)
        assertTrue("Earlier assistant message should compose initially", earlierAssistantBefore >= 1)
        assertTrue("Streaming message should compose initially", streamingBefore >= 1)

        repeat(20) { index ->
            val chunkNumber = index + 1
            compose.runOnIdle {
                val current = conversationState.value
                val updatedLastNode = current.messageNodes.last().copy(
                    messages = listOf(
                        UIMessage(
                            id = streamingMessageId,
                            role = MessageRole.ASSISTANT,
                            parts = listOf(UIMessagePart.Text("Chunk 0 .. Chunk $chunkNumber")),
                        ),
                    ),
                )
                conversationState.value = current.copy(
                    messageNodes = current.messageNodes.dropLast(1) + updatedLastNode,
                )
            }
            compose.mainClock.advanceTimeBy(80)
            compose.waitForIdle()
        }

        // The Markdown renderer can publish its last layout after the final simulated frame.
        val lastChunk = hasText("Chunk 0 .. Chunk 20", substring = true)
        compose.waitUntil(2_000) {
            compose.mainClock.advanceTimeByFrame()
            compose.onAllNodes(lastChunk).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNode(lastChunk).assertExists()

        val topBarDelta = (counts["TopBar"] ?: 0) - topBarBefore
        val conversationListDelta = (counts["ConversationList"] ?: 0) - conversationListBefore
        val earlierUserDelta = (counts["ChatMessage:$earlierUserNodeId"] ?: 0) - earlierUserBefore
        val earlierAssistantDelta = (counts["ChatMessage:$earlierAssistantNodeId"] ?: 0) - earlierAssistantBefore
        val streamingDelta = (counts["ChatMessage:$streamingNodeId"] ?: 0) - streamingBefore

        assertTrue("TopBar should recompose at most once during streaming, actual delta=$topBarDelta", topBarDelta <= 1)
        assertTrue(
            "ConversationList should recompose at most once during streaming, actual delta=$conversationListDelta",
            conversationListDelta <= 1,
        )
        assertTrue(
            "Earlier user ChatMessage should recompose at most once during streaming, actual delta=$earlierUserDelta",
            earlierUserDelta <= 1,
        )
        assertTrue(
            "Earlier assistant ChatMessage should recompose at most once during streaming, actual delta=$earlierAssistantDelta",
            earlierAssistantDelta <= 1,
        )
        assertTrue(
            "Active streaming ChatMessage should recompose for streamed chunks, actual delta=$streamingDelta",
            streamingDelta >= 1
        )
    }
}
