package me.rerere.rikkahub.data.ai.tools

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import me.rerere.ai.core.Tool
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.workspace.WorkspaceLayout
import me.rerere.workspace.WorkspaceType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class ToolApprovalModeTest {
    @Test
    fun `store defaults safely and persists the live selection separately for each assistant`() {
        val first = Uuid.random()
        val second = Uuid.random()
        val saved = mutableMapOf(second.toString() to "unknown")
        fun open() = ToolApprovalModeStore(saved::get, saved::clear) { key, value -> saved[key] = value }
        val store = open()
        val firstMode = store.modeFlow(first)
        val secondMode = store.modeFlow(second)

        assertEquals(ToolApprovalMode.ASK, firstMode.value)
        assertEquals(ToolApprovalMode.ASK, secondMode.value)
        store.setMode(first, ToolApprovalMode.ACCEPT_EDITS)
        assertEquals(ToolApprovalMode.ACCEPT_EDITS, firstMode.value)
        assertEquals(ToolApprovalMode.ASK, secondMode.value)
        assertEquals(ToolApprovalMode.ACCEPT_EDITS, open().modeFlow(first).value)
    }

    @Test
    fun restoringSettingsRevokesLiveAndUnloadedGrantsEvenForReusedIds() {
        val liveId = Uuid.random()
        val unloadedId = Uuid.random()
        val saved = mutableMapOf(unloadedId.toString() to ToolApprovalMode.AUTO.name)
        fun open() = ToolApprovalModeStore(saved::get, saved::clear) { key, value -> saved[key] = value }
        val store = open()
        val live = store.modeFlow(liveId)
        store.setMode(liveId, ToolApprovalMode.FULL)
        store.resetForSettingsRestore()
        assertEquals(ToolApprovalMode.ASK, live.value)
        assertEquals(ToolApprovalMode.ASK, open().modeFlow(liveId).value)
        assertEquals(ToolApprovalMode.ASK, open().modeFlow(unloadedId).value)
    }

    @Test
    fun `existing tool reads the current mode and retains execution and approval revision`() {
        var mode = ToolApprovalMode.ASK
        val original = tool("ext__example__test", originalApproval = true).copy(approvalRevision = "revision")
        val wrapped = original.withApprovalMode(mode = { mode })
        val input = Json.parseToJsonElement("{}")

        assertTrue(wrapped.needsApproval(input))
        mode = ToolApprovalMode.FULL
        assertFalse(wrapped.needsApproval(input))
        mode = ToolApprovalMode.ASK
        assertTrue(wrapped.needsApproval(input))
        assertSame(original.execute, wrapped.execute)
        assertEquals(original.approvalRevision, wrapped.approvalRevision)
        assertTrue(needsApproval("ask_user", ToolApprovalMode.FULL))
    }

    @Test
    fun `review requires live auto mode and cannot override hard approval or grant access`() {
        var mode = ToolApprovalMode.AUTO
        val input = Json.parseToJsonElement("""{"command":"pwd"}""")
        val shell = tool("workspace_shell").withApprovalMode(mode = { mode })
        for (current in ToolApprovalMode.entries) {
            mode = current
            assertEquals(current == ToolApprovalMode.AUTO, shell.canReview(input))
        }
        mode = ToolApprovalMode.AUTO
        assertFalse(tool("workspace_shell", true).withApprovalMode(mode = { mode }).canReview(input))
        assertFalse(shell.canReview(Json.parseToJsonElement("""{"command":"ls && echo hi"}""")))
        val text = Json.parseToJsonElement("""{"text":"hello"}""")
        assertTrue(tool("text_to_speech").withApprovalMode(mode = { mode }).canReview(text))
        assertFalse(tool("text_to_speech", true).withApprovalMode(mode = { mode }).canReview(text))
        for (name in listOf(
            "ask_user", "eval_javascript", "ext__example__run", "extension_bind", "extension_upsert",
            "extension_files", "settings_patch", "phone_use", "mcp__A__action", "unknown",
        )) {
            assertFalse(name, tool(name).withApprovalMode(mode = { mode }).canReview(text))
        }
    }

    @Test
    fun `unknown tools and sensitive or destructive operations require explicit approval`() {
        val calls = listOf(
            "memory_delete", "workspace_shell", "workspace_shell_kill", "clipboard_tool", "eval_javascript",
            "text_to_speech", "phone_use", "calendar_create", "assistant_delete", "settings_rollback",
            "extension_upsert", "extension_edit", "extension_files", "extension_bind", "extension_delete",
            "skill_write", "skill_edit", "skill_delete", "save_skill", "ext__sample__get",
            "mcp__Sample__read_only", "new_tool",
        )
        for (name in calls) {
            for (mode in ToolApprovalMode.entries - ToolApprovalMode.FULL) {
                assertTrue("$name in $mode", needsApproval(name, mode))
            }
        }
    }

    @Test
    fun `reads remain available and original read protection is preserved`() {
        val reads = listOf(
            "memory_read" to "{}", "workspace_read_file" to "{}", "calendar_query" to "{}",
            "settings_get" to "{}", "extension_get" to "{}", "skill_get" to "{}",
            "clipboard_tool" to """{"action":"read"}""",
            "phone_use" to """{"action":"observe"}""",
            "phone_use" to """{"action":"list_apps"}""",
            "use_skill" to """{"name":"demo"}""",
        )
        for (mode in ToolApprovalMode.entries - ToolApprovalMode.FULL) {
            for ((name, input) in reads) {
                assertFalse("$name in $mode", needsApproval(name, mode, input))
                assertTrue("$name in $mode", needsApproval(name, mode, input, originalApproval = true))
            }
            assertTrue(needsApproval("clipboard_tool", mode, """{"action":"read","text":"also write"}"""))
            assertTrue(needsApproval("phone_use", mode, """{"action":"observe","submit":true}"""))
            assertTrue(needsApproval("phone_use", mode, """{"action":"screenshot"}"""))
            assertTrue(needsApproval("phone_use", mode, """{"action":"type","text":"test","submit":true}"""))
            assertTrue(needsApproval("use_skill", mode, """{"name":"remote","server":"Sample"}"""))
        }
    }

    @Test
    fun `only ordinary settings text edits skip approval in edit modes`() {
        val id = Uuid.random()
        fun edit(path: String, newText: String = "New wording") =
            """{"path":"$path","revision":"revision","edits":[{"oldText":"Old wording","newText":"$newText"}]}"""
        val ordinary = edit("/assistants[id=$id]/systemPrompt")

        assertTrue(needsApproval("settings_edit", ToolApprovalMode.ASK, ordinary, originalApproval = true))
        for (mode in listOf(ToolApprovalMode.ACCEPT_EDITS, ToolApprovalMode.AUTO)) {
            assertFalse(needsApproval("settings_edit", mode, ordinary, originalApproval = true))
            assertTrue(needsApproval("settings_edit", mode, edit("/assistants/0/systemPrompt")))
            assertTrue(needsApproval("settings_edit", mode, edit("/assistants[id=$id]/messageTemplate")))
            assertTrue(needsApproval("settings_edit", mode, edit("/assistants[id=$id]/mcpServers")))
            assertTrue(needsApproval("settings_edit", mode, edit("/providers[id=$id]/apiKey")))
            assertTrue(needsApproval("settings_edit", mode, edit("/titlePrompt", "")))
            assertTrue(needsApproval("settings_edit", mode, edit("/titlePrompt", "api_key=sk-test-private-key")))
        }
    }

    @Test
    fun `auto allows known display toggles while mixed and structural patches require approval`() {
        val toggle = """{"op":"replace","path":"/displaySetting/showModelIcon","value":true}"""
        fun patch(vararg operations: String) = """{"operations":[${operations.joinToString()}]}"""
        val auto = ToolApprovalMode.AUTO
        assertTrue(needsApproval("settings_patch", ToolApprovalMode.ACCEPT_EDITS, patch(toggle)))
        assertFalse(needsApproval("settings_patch", auto, patch(toggle), originalApproval = true))
        for (operation in listOf(
            """{"op":"replace","path":"/displaySetting/allowHtmlCardExternalResources","value":true}""",
            """{"op":"replace","path":"/displaySetting/showModelIcon","value":"true"}""",
            """{"op":"remove","path":"/displaySetting/showModelIcon"}""",
            """{"op":"merge","path":"/displaySetting","value":{"showModelIcon":true}}""",
            """{"op":"replace","path":"/titlePrompt","value":"New wording"}""",
        )) {
            assertTrue(operation, needsApproval("settings_patch", auto, patch(toggle, operation)))
        }
        val lorebook = """{"lorebook_id":"${Uuid.random()}","entry_ids":["${Uuid.random()}"],"enabled":true"""
        assertTrue(needsApproval("lorebook_toggle_entry", ToolApprovalMode.ACCEPT_EDITS, "$lorebook}"))
        assertFalse(needsApproval("lorebook_toggle_entry", auto, "$lorebook}", originalApproval = true))
        assertTrue(needsApproval("lorebook_toggle_entry", auto, """$lorebook,"constant_active":true}"""))
    }

    @Test
    fun `memory edits keep version checks and require approval for deletions and full overwrites`() {
        val append = """{"path":"/topics/test.md","if_version":"current","content":"A new note"}"""
        val replace = """{"path":"/topics/test.md","if_version":"current","old_str":"Before","new_str":"After"}"""
        val edits = ToolApprovalMode.ACCEPT_EDITS

        assertTrue(needsApproval("memory_append", ToolApprovalMode.ASK, append))
        assertFalse(needsApproval("memory_append", edits, append))
        assertFalse(needsApproval("memory_write", edits, append.replace("current", "new")))
        assertFalse(needsApproval("memory_str_replace", edits, replace))
        assertTrue(needsApproval("memory_write", edits, append))
        assertTrue(needsApproval("memory_str_replace", edits, replace.replace("After", "")))
        assertTrue(needsApproval("memory_append", edits, append.replace("A new note", "123-45-6789")))
    }

    @Test
    fun `workspace edit modes preserve original protection and only accept structurally bounded edits`() {
        val input = """{"workspace":"local","path":"/workspace/note.md","old_text":"Before","new_text":"After"}"""
        val mode = ToolApprovalMode.ACCEPT_EDITS
        val editor = tool("workspace_edit_file").withApprovalMode(mode = { mode }) { _, creating -> !creating }

        assertFalse(editor.needsApproval(Json.parseToJsonElement(input)))
        assertTrue(editor.needsApproval(Json.parseToJsonElement(input.replace("After", ""))))
        assertTrue(editor.needsApproval(Json.parseToJsonElement(input.dropLast(1) + ""","replace_all":true}""")))
        assertTrue(tool("workspace_edit_file", originalApproval = true)
            .withApprovalMode(mode = { mode }) { _, _ -> true }.needsApproval(Json.parseToJsonElement(input)))
        val create = """{"workspace":"local","path":"/workspace/note.md","text":"New note","overwrite":"""
        val writer = tool("workspace_write_file").withApprovalMode(mode = { mode }) { _, creating -> creating }
        assertFalse(writer.needsApproval(Json.parseToJsonElement("${create}false}")))
        assertTrue(writer.needsApproval(Json.parseToJsonElement("${create}true}")))
    }

    @Test
    fun `automatic edits require exactly one literal match including overlapping occurrences`() {
        assertEquals("start\nnew\nend", uniqueExactEdit("start\nold\nend", "old", "new")?.updated)
        assertNull(uniqueExactEdit("start\nactual\nend", "start\nexpected\nend", "new"))
        assertNull(uniqueExactEdit("start\n  old\nend", "start\nold\nend", "new"))
        assertNull(uniqueExactEdit("aaa", "aa", "x"))
        assertNull(uniqueExactEdit("one two one", "one", "x"))
        assertNull(uniqueExactEdit("old", "", "new"))
    }

    @Test
    fun `only full mode bypasses the stricter automatic edit executor`() = runBlocking {
        var mode = ToolApprovalMode.ACCEPT_EDITS
        val executed = mutableListOf<String>()
        val editor = tool("workspace_edit_file").copy(
            execute = { executed += "normal"; emptyList() },
            executeAuto = { executed += "exact"; emptyList() },
        ).withApprovalMode(mode = { mode }) { _, _ -> true }
        val args = Json.parseToJsonElement("""{"old_text":"before","new_text":"after"}""")
        for (current in listOf(ToolApprovalMode.ACCEPT_EDITS, ToolApprovalMode.AUTO, ToolApprovalMode.FULL)) {
            mode = current
            assertFalse(editor.needsApproval(args))
            checkNotNull(editor.executeAuto)(args)
        }
        assertEquals(listOf("exact", "exact", "normal"), executed)
    }

    @Test
    fun `only plain text in the bound local private workspace files area is eligible`() {
        val local = BoundWorkspace(
            entity = WorkspaceEntity(id = "local-id", name = "local", root = "local", createdAt = 0, updatedAt = 0),
            layout = WorkspaceLayout(
                workspaceDir = "/workspace",
                writableRoots = listOf("/workspace", "/tmp", "/workspace/shared"),
                approvalRoots = listOf("/workspace/protected"),
            ),
        )
        fun input(path: String, label: String = local.label) =
            Json.parseToJsonElement("""{"workspace":"$label","path":"$path"}""").jsonObject

        assertEquals("docs/note.md", workspaceAutoEditRelativePath(local, input("/workspace/docs/note.md")))
        for (path in listOf(
            "/workspace/../tmp/note.md", "/workspace/folder/../note.md", "/workspace/protected/note.md",
            "/workspace/shared/note.md", "/workspace/.git/note.md", "/workspace/unknown.sh", "/workspace2/note.md",
            "/workspace/credentials.txt", "/workspace/Secrets/key.md", "/workspace/keys/id_rsa.txt",
        )) {
            assertNull(path, workspaceAutoEditRelativePath(local, input(path)))
        }
        assertNull(workspaceAutoEditRelativePath(local, input("/workspace/note.md", "unknown")))
        val remote = local.copy(entity = local.entity.copy(type = WorkspaceType.SANDBOX.name))
        assertNull(workspaceAutoEditRelativePath(remote, input("/workspace/note.md")))
    }

    private fun tool(name: String, originalApproval: Boolean = false) =
        Tool(name = name, description = "", needsApproval = { originalApproval }, execute = { emptyList() })

    private fun needsApproval(name: String, mode: ToolApprovalMode, input: String = "{}", originalApproval: Boolean = false) =
        tool(name, originalApproval).withApprovalMode(mode = { mode }).needsApproval(Json.parseToJsonElement(input))
}
