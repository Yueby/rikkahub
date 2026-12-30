package me.rerere.rikkahub.ui.floating

import me.rerere.ai.ui.ToolApprovalState
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.model.PendingToolApproval
import me.rerere.rikkahub.enhancement.settingsagent.SettingsAgentToolNames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.uuid.Uuid

class FloatingToolApprovalTest {
    private fun pendingTool(
        toolName: String,
        input: String,
        toolCallId: String = "call-1",
        approvalRevision: String? = null,
    ) = UIMessagePart.Tool(
        toolCallId = toolCallId,
        toolName = toolName,
        input = input,
        approvalState = ToolApprovalState.Pending(),
        approvalRevision = approvalRevision,
    )

    @Test
    fun `PendingRequestKey preserves state for same tool instance and resets for new instance even with same toolCallId`() {
        val messageId = Uuid.random()
        val toolA = pendingTool("workspace_shell", """{"command":"ls"}""", toolCallId = "same-id")
        val toolB = pendingTool("workspace_shell", """{"command":"ls"}""", toolCallId = "same-id")

        val keyA1 = PendingToolApproval(messageId, toolA).requestKey()
        val keyA2 = PendingToolApproval(messageId, toolA).requestKey()
        val keyB = PendingToolApproval(messageId, toolB).requestKey()
        val keyOtherMsg = PendingToolApproval(Uuid.random(), toolA).requestKey()

        assertEquals(keyA1, keyA2)
        assertEquals(keyA1.hashCode(), keyA2.hashCode())
        assertNotEquals(keyA1, keyB)
        assertNotEquals(keyA1, keyOtherMsg)
    }

    @Test
    fun `malformed JSON input is marked malformed and never exposes raw input`() {
        val raw = """{"command":"curl -H 'Authorization: Bearer sk-supersecret999'"""
        val parsed = parseFloatingToolArguments(raw)
        assertTrue(parsed is ParsedFloatingToolInput.Malformed)
        assertTrue(parsed.isMalformed)
        assertFalse(parsed.asJsonElement.toString().contains("sk-supersecret999"))
    }

    @Test
    fun `redactFloatingToolArguments strips both structured and free-text secrets across all tools`() {
        val mcpInput = """{
            "apiKey": "plain-secret-key",
            "endpoint": "https://user:pass123@example.com/hook?token=tok_abc999",
            "note": "Authorization: Bearer sk-live_secret_123456"
        }"""
        val mcpFormatted = formatFloatingRedactedJson(
            "mcp__srv__send",
            parseFloatingToolArguments(mcpInput).asJsonElement,
        ).text
        assertFalse(mcpFormatted.contains("plain-secret-key"))
        assertFalse(mcpFormatted.contains("pass123"))
        assertFalse(mcpFormatted.contains("tok_abc999"))
        assertFalse(mcpFormatted.contains("sk-live_secret_123456"))

        val patchInput = """{
            "operations": [
                {"op": "replace", "path": "/providers/0/apiKey", "value": "sk-provider-secret-999"},
                {"op": "replace", "path": "/assistants/0/customHeaders/Authorization", "value": "Bearer hdr-secret-888"}
            ],
            "reason": "更新凭据 api_key=leak_in_reason"
        }"""
        val patchFormatted = formatFloatingRedactedJson(
            SettingsAgentToolNames.SETTINGS_PATCH,
            parseFloatingToolArguments(patchInput).asJsonElement,
        ).text
        assertFalse(patchFormatted.contains("sk-provider-secret-999"))
        assertFalse(patchFormatted.contains("hdr-secret-888"))
        assertFalse(patchFormatted.contains("leak_in_reason"))

        val shellInput = """{"command":"curl -H \"Authorization: Bearer sk-shell_secret_777\" https://a.test?api_key=xyz999"}"""
        val shellFormatted = formatFloatingRedactedJson(
            "workspace_shell",
            parseFloatingToolArguments(shellInput).asJsonElement,
        ).text
        assertFalse(shellFormatted.contains("sk-shell_secret_777"))
        assertFalse(shellFormatted.contains("xyz999"))
    }

    @Test
    fun `truncateFloatingPreviewText respects surrogate pairs and reports truncation`() {
        val emoji = "\uD83D\uDE80"
        val sample = "a$emoji" + "b"
        val bounded = truncateFloatingPreviewText(sample, maxChars = 2)
        assertTrue(bounded.truncated)
        assertEquals(4, bounded.totalChars)
        assertEquals("a", bounded.text)
    }

    @Test
    fun `floating overlay UI sources obey service constraints and use no fixed colors or dialogs`() {
        val candidateRoots = listOf(
            File("src/main/java/me/rerere/rikkahub/ui/floating"),
            File("app/src/main/java/me/rerere/rikkahub/ui/floating"),
        )
        val floatingDir = candidateRoots.firstOrNull { it.isDirectory }
        assertNotNull("Expected ui/floating directory to exist", floatingDir)

        val files = listOf("ChatFloatingContent.kt", "FloatingToolApprovalCard.kt")
            .map { File(floatingDir!!, it) }
        val forbiddenTokens = listOf(
            "ModalBottomSheet",
            "AlertDialog",
            "SimpleInputDialog",
            "EditorSheet",
            "HighlightCodeBlock",
            "LocalNavController",
            "BackHandler",
            "rememberLauncherForActivityResult",
            "LocalActivity",
            "Color(0x",
        )
        for (file in files) {
            assertTrue("Expected ${file.name} to exist", file.isFile)
            // Strip comment lines before checking so doc comments explaining why something is avoided do not false-positive.
            val codeWithoutComments = file.readLines()
                .filterNot { line ->
                    val t = line.trim()
                    t.startsWith("//") || t.startsWith("*") || t.startsWith("/*")
                }
                .joinToString("\n")
            for (token in forbiddenTokens) {
                assertFalse(
                    "${file.name} must not use forbidden overlay/color token '$token'",
                    codeWithoutComments.contains(token),
                )
            }
        }
    }
}
