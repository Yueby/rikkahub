package me.rerere.rikkahub.ui.pages.chat

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.collectAsLazyPagingItems
import androidx.test.ext.junit.runners.AndroidJUnit4
import dev.chrisbanes.haze.rememberHazeState
import kotlinx.coroutines.flow.MutableStateFlow
import me.rerere.ai.core.MessageRole
import me.rerere.ai.ui.UIMessage
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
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
import kotlin.uuid.Uuid

@RunWith(AndroidJUnit4::class)
class ChatStreamingRecompositionTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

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

        compose.onNodeWithText("Chunk 0 .. Chunk 20", substring = true).assertExists()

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
