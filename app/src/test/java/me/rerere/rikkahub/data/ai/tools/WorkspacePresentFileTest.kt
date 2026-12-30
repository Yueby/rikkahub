package me.rerere.rikkahub.data.ai.tools

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.core.InputSchema
import me.rerere.ai.core.ToolApprovalRequiredException
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.dao.WorkspaceDAO
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.model.SandboxService
import me.rerere.rikkahub.data.model.SandboxWorkspaceSettings
import me.rerere.rikkahub.data.model.SshWorkspaceSettings
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.presentedFileRelativePath
import me.rerere.rikkahub.data.repository.sourceKey
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.workspace.HostShellRunner
import me.rerere.workspace.RootfsInstaller
import me.rerere.workspace.WorkspaceCommandResult
import me.rerere.workspace.WorkspaceLayout
import me.rerere.workspace.WorkspaceManager
import me.rerere.workspace.WorkspaceShellContext
import me.rerere.workspace.WorkspaceShellRunner
import me.rerere.workspace.WorkspaceType
import me.rerere.workspace.sandbox.SandboxIdStore
import me.rerere.workspace.sandbox.SandboxSessions
import me.rerere.workspace.ssh.SshConnectionPool
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspacePresentFileTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val local =
        WorkspaceEntity(id = "workspace-id", name = "Local", root = "local", createdAt = 0, updatedAt = 0)
    private val ssh = local.copy(
        type = WorkspaceType.SSH.name,
        sshConfig = JsonInstant.encodeToString(
            SshWorkspaceSettings(host = "new.example", username = "user", remoteDir = "/new")
        ),
    )
    private val sandboxConfig = SandboxWorkspaceSettings(
        service = SandboxService.E2B,
        apiUrl = "https://api.example",
        domain = "example",
        template = "base",
        workspaceDir = "/home/user",
    )
    private val sandbox = local.copy(
        id = "sandbox-workspace",
        name = "Cloud",
        type = WorkspaceType.SANDBOX.name,
        sandboxConfig = JsonInstant.encodeToString(sandboxConfig),
        sandboxId = "instance-one",
        toolApprovals = """{"workspace_present_file":true}""",
    )

    @Test
    fun `workspace tools describe the actual environment and preserve short reads and approvals`() = runBlocking {
        withRepository(SwitchingDao(ssh, ssh)) { repository ->
            val target = BoundWorkspace(ssh, checkNotNull(repository.layout(ssh.id)))
            val tools = createWorkspaceTools(listOf(target), repository)
            assertFalse(tools.any { it.name in WorkspaceFileWriteToolNames })
            for (tool in tools) {
                assertFalse(tool.description.contains("Rootfs"))
                val schema = tool.parameters() as InputSchema.Obj
                assertFalse(schema.properties.toString().contains("Rootfs"))
                if (tool.name == "workspace_shell") {
                    assertTrue(tool.description.contains("SSH"))
                    assertTrue(tool.description.contains("/new"))
                    assertFalse("run_in_background" in schema.properties)
                    assertTrue(tool.needsApproval(buildJsonObject { put("workspace", target.label) }))
                }
            }
        }
        withRepository(SwitchingDao(local, local)) { repository ->
            val target = BoundWorkspace(local, checkNotNull(repository.layout(local.id)))
            val tools = createWorkspaceTools(listOf(target), repository)
            val present = tools.single { it.name == WORKSPACE_PRESENT_FILE_TOOL_NAME }
            val schema = present.parameters() as InputSchema.Obj
            assertFalse("workspace" in schema.properties)
            assertEquals(listOf("path"), schema.required)
            val read = tools.single { it.name == "workspace_read_file" }
            assertTrue(read.description.contains("Rootfs"))
            assertTrue(
                (read.parameters() as InputSchema.Obj).properties.keys.containsAll(listOf("offset", "limit", "query"))
            )
            val args = buildJsonObject {
                put("workspace", target.label)
                put("path", "/workspace/report.txt")
            }
            assertFalse(read.needsApproval(args))
            val part = read.execute(args).single() as UIMessagePart.Text
            assertEquals("""{"path":"/workspace/report.txt","text":"original"}""", part.text)
        }
    }

    @Test
    fun `automatic workspace edits reject a whitespace-only match in the current file before writing`() = runBlocking {
        withRepository(SwitchingDao(local, local)) { repository ->
            val target = BoundWorkspace(local, checkNotNull(repository.layout(local.id)))
            val editor = createWorkspaceTools(listOf(target), repository).single { it.name == "workspace_edit_file" }
            val path = "${target.layout.workspaceDir}/report.txt"
            val input = buildJsonObject {
                put("workspace", target.label)
                put("path", path)
                put("old_text", "  original")
                put("new_text", "replacement")
            }
            for (mode in listOf(ToolApprovalMode.ACCEPT_EDITS, ToolApprovalMode.AUTO)) {
                val wrapped = editor.withApprovalMode(mode = { mode }) { _, _ -> true }
                assertFalse(wrapped.needsApproval(input))
                val result = checkNotNull(wrapped.executeAuto)(input).single() as UIMessagePart.Text
                val output = Json.parseToJsonElement(result.text).jsonObject
                assertEquals(JsonPrimitive("unique_exact_match_required"), output["code"])
                assertEquals("original", repository.readAbsoluteTextForEdit(local.id, path).first)
            }
        }
    }

    @Test
    fun `present file requires a bound target and uses that target's approval`() = runBlocking {
        val dao = SwitchingDao(local, local)
        withRepository(dao) { repository ->
            val onDevice = BoundWorkspace(local, WorkspaceLayout("/workspace", listOf("/workspace")))
            val cloud = BoundWorkspace(sandbox, WorkspaceLayout("/home/user", listOf("/home/user")))
            val tools = createWorkspaceTools(listOf(onDevice, cloud), repository)
            val present = tools.single { it.name == WORKSPACE_PRESENT_FILE_TOOL_NAME }
            val schema = present.parameters() as InputSchema.Obj
            assertTrue("workspace" in schema.properties)
            assertEquals(listOf("workspace", "path"), schema.required)
            fun input(label: String?) = buildJsonObject {
                label?.let { put("workspace", it) }
                put("path", "/workspace/report.txt")
            }
            assertFalse(present.needsApproval(input(onDevice.label)))
            assertTrue(present.needsApproval(input(cloud.label)))
            for (label in listOf(null, "unbound", cloud.id)) {
                val error = runCatching { present.execute(input(label)) }.exceptionOrNull()
                assertTrue(error is IllegalStateException)
            }
            val single = createWorkspaceTools(listOf(onDevice), repository)
                .single { it.name == WORKSPACE_PRESENT_FILE_TOOL_NAME }
            assertTrue(runCatching { single.execute(input(cloud.label)) }.exceptionOrNull() is IllegalStateException)
            assertEquals(0, dao.reads)
        }
    }

    @Test
    fun `sandbox file source follows the instance and directory without exposing credentials`() {
        val key = sandbox.sourceKey()
        assertTrue(key.startsWith("sandbox:"))
        assertNotEquals(key, sandbox.copy(sandboxId = "instance-two").sourceKey())
        fun source(
            config: SandboxWorkspaceSettings
        ) = sandbox.copy(sandboxConfig = JsonInstant.encodeToString(config)).sourceKey()
        assertNotEquals(key, source(sandboxConfig.copy(workspaceDir = "/elsewhere")))
        assertNotEquals(key, source(sandboxConfig.copy(apiUrl = "https://other.example")))
        assertEquals(key, source(sandboxConfig.copy(encryptedApiKey = "changed")))
    }

    @Test
    fun `sandbox reset before or during export rejects the old card before backend access`() = runBlocking {
        val replacement = sandbox.copy(sandboxId = "instance-two")
        for (before in listOf(sandbox, replacement)) {
            withRepository(SwitchingDao(before, replacement)) { repository ->
                val error = runCatching {
                    repository.exportFileToIsolatedCache(
                        sandbox.id,
                        "report.txt",
                        temp.newFolder(),
                        sandbox.sourceKey()
                    )
                }.exceptionOrNull()
                assertEquals("Workspace source changed since this file card was created", error?.message)
            }
        }
    }

    @Test
    fun `edited files refuse missing or stale sandbox sources without creating an instance`() = runBlocking {
        val replacement = sandbox.copy(sandboxId = "instance-two")
        for ((initial, current, key) in listOf(
            Triple(sandbox, sandbox, null),
            Triple(replacement, replacement, sandbox.sourceKey()),
            Triple(sandbox, replacement, sandbox.sourceKey()),
            Triple(sandbox, sandbox.copy(sandboxId = null), sandbox.sourceKey()),
        )) {
            withRepository(SwitchingDao(initial, current)) { repository ->
                val error = runCatching {
                    repository.exportAbsoluteFileToCache(sandbox.id, "/home/user/report.txt", temp.newFolder(), key)
                }.exceptionOrNull()
                assertEquals("Workspace source changed since this file card was created", error?.message)
            }
        }
    }

    @Test
    fun `sandbox edit cannot write text based on a reset instance`() = runBlocking {
        val reset = sandbox.copy(sandboxId = null)
        val recreated = sandbox.copy(sandboxId = "instance-two")
        for ((snapshot, current) in listOf(reset to reset, recreated to recreated, sandbox to reset)) {
            val dao = SwitchingDao(snapshot, current)
            withRepository(dao) { repository ->
                val error = runCatching {
                    repository.writeAbsoluteTextWithSource(
                        sandbox.id,
                        "/home/user/report.txt",
                        "updated text from the original instance",
                        overwrite = true,
                        expectedSourceKey = sandbox.sourceKey(),
                    )
                }.exceptionOrNull()
                val expectedMessage = if (snapshot == current) {
                    "Workspace source changed since the file was read. Read it again before editing."
                } else {
                    "Sandbox changed before the file operation. Try again."
                }
                assertEquals(expectedMessage, error?.message)
            }
        }
    }

    @Test
    fun `text windows bound escaped JSON and continue at Unicode boundaries`() {
        val window = TextWindow.from(buildJsonObject {})
        val page = workspaceTextPage("/x", "\u0001".repeat(100_000), window, null)
        assertTrue(page.length <= MAX_TOOL_OUTPUT_CHARS)
        val result = Json.parseToJsonElement(page).jsonObject
        val size = result.getValue("text").jsonPrimitive.content.length
        assertTrue(size in 1..window.limit)
        assertEquals(JsonPrimitive(size), result["nextOffset"])
        val emoji = workspaceTextPage("/x", "a🌍b", TextWindow(1, 1), null)
        assertEquals(JsonPrimitive(3), Json.parseToJsonElement(emoji).jsonObject["nextOffset"])
        assertTrue(emoji.contains("🌍"))
        for (invalid in listOf("""{"offset":-1}""", """{"limit":0}""", """{"limit":1000000}""")) {
            assertThrows(
                IllegalArgumentException::class.java
            ) { TextWindow.from(Json.parseToJsonElement(invalid).jsonObject) }
        }
    }

    @Test
    fun `query is literal with short context and explicit continuation or no match`() {
        val text = "x".repeat(5000) + ".*abc.*" + "y".repeat(5000)
        fun read(offset: Int) = Json.parseToJsonElement(
            workspaceTextPage("/x", text, TextWindow(offset, 1000), ".*")
        ).jsonObject
        val first = read(0)
        assertEquals(JsonPrimitive(5000), first["matchOffset"])
        assertEquals(JsonPrimitive(5005), first["nextOffset"])
        assertTrue(first.getValue("text").jsonPrimitive.content.length < 1000)
        assertFalse("nextOffset" in read(5005))
        assertEquals(JsonPrimitive(false), read(5010)["found"])
    }

    @Test
    fun `converts absolute paths in local and remote workspace roots`() {
        for (root in listOf("/workspace", "/home/team/project", "/")) {
            val layout = WorkspaceLayout(workspaceDir = root, writableRoots = listOf(root))
            assertEquals(
                "out/report.csv",
                layout.presentedFileRelativePath("${root.trimEnd('/')}/out/report.csv"),
            )
        }
    }

    @Test
    fun `rejects paths outside the root and ambiguous relative paths`() {
        val layout = WorkspaceLayout(workspaceDir = "/workspace", writableRoots = listOf("/workspace"))
        for (path in listOf(
            "out/report.csv",
            "/workspace",
            "/workspace/",
            "/workspace-other/report.csv",
            "/workspace/../report.csv",
            "/workspace/./report.csv",
            "/workspace//workspace-report.csv",
            "/workspace/out\\report.csv",
        )) {
            assertThrows(path, IllegalArgumentException::class.java) { layout.presentedFileRelativePath(path) }
        }
    }

    @Test
    fun `stat and source key use the same workspace snapshot`() = runBlocking {
        val dao = SwitchingDao(local, ssh)
        withRepository(dao) { repository ->
            val (file, sourceKey) = repository.statWorkspaceFileWithSource(local.id, "/workspace/report.txt")
            assertEquals("report.txt", file.path)
            assertEquals(8L, file.sizeBytes)
            assertEquals("local:${local.id}", sourceKey)
            assertEquals(1, dao.reads)
        }
    }

    @Test
    fun `export uses the backend from the verified snapshot`() = runBlocking {
        val dao = SwitchingDao(local, ssh.copy(sshConfig = null))
        withRepository(dao) { repository ->
            val exported = repository.exportFileToIsolatedCache(
                local.id,
                "report.txt",
                temp.newFolder(),
                expectedSourceKey = "local:${local.id}",
            )
            assertEquals("original", exported.readText())
            assertEquals(1, dao.reads)
        }
    }

    @Test
    fun `export rejects a changed SSH source before accessing the backend`() = runBlocking {
        val dao = SwitchingDao(ssh, local)
        withRepository(dao) { repository ->
            val error = runCatching {
                repository.exportFileToIsolatedCache(
                    ssh.id,
                    "report.txt",
                    temp.newFolder(),
                    expectedSourceKey = "ssh:old.example:22:user:/old",
                )
            }.exceptionOrNull()
            assertEquals("Workspace source changed since this file card was created", error?.message)
            assertEquals(1, dao.reads)
        }
    }

    @Test
    fun `shell review cannot use a stale workspace override after approval becomes required`() = runBlocking {
        val allowed = local.copy(toolApprovals = """{"workspace_shell":false}""")
        val dao = SwitchingDao(allowed)
        val commands = mutableListOf<String>()
        val runner = object : WorkspaceShellRunner {
            override fun execute(context: WorkspaceShellContext): WorkspaceCommandResult {
                commands += context.command
                return WorkspaceCommandResult(exitCode = 0, stdout = "/workspace", stderr = "")
            }
        }

        withRepository(dao, runner) { repository ->
            val workspace = BoundWorkspace(
                entity = checkNotNull(repository.getById(local.id)),
                layout = WorkspaceLayout("/workspace", listOf("/workspace")),
            )
            val input = buildJsonObject {
                put("workspace", workspace.label)
                put("command", "pwd")
            }
            var mode = ToolApprovalMode.AUTO
            val shell = createWorkspaceTools(listOf(workspace), repository).single {
                it.name ==
                    WORKSPACE_SHELL_TOOL_NAME
            }
                .withApprovalMode(mode = { mode })
            for (current in ToolApprovalMode.entries) {
                mode = current
                assertEquals(current != ToolApprovalMode.FULL, shell.needsApproval(input))
                assertEquals(current == ToolApprovalMode.AUTO, shell.canReview(input))
            }
            mode = ToolApprovalMode.AUTO

            val reviewed = checkNotNull(shell.executeReviewed)
            reviewed(input) { shell.canReview(input) }
            assertEquals(listOf("pwd"), commands)

            assertTrue(repository.setToolApproval(local.id, WORKSPACE_SHELL_TOOL_NAME, needsApproval = true))
            assertTrue(shell.canReview(input))
            val failure = runCatching { reviewed(input) { shell.canReview(input) } }.exceptionOrNull()

            assertTrue(failure is ToolApprovalRequiredException)
            assertEquals(listOf("pwd"), commands)

            shell.execute(input)
            assertEquals(listOf("pwd", "pwd"), commands)
        }
    }

    private suspend fun withRepository(
        dao: WorkspaceDAO,
        shellRunner: WorkspaceShellRunner = HostShellRunner(),
        test: suspend (WorkspaceRepository) -> Unit,
    ) {
        val manager = WorkspaceManager(temp.newFolder(), shellRunner = shellRunner)
        manager.ensureWorkspace(local.root)
        File(manager.filesDir(local.root), "report.txt").writeText("original")
        val job = Job()
        val scope = CoroutineScope(job + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "settings.preferences_pb") }
        try {
            SshConnectionPool().use { pool ->
                val sessions = SandboxSessions(OkHttpClient(), object : SandboxIdStore {
                    override fun load(workspaceId: String) = dao.getSandboxId(workspaceId)
                    override fun save(workspaceId: String, sandboxId: String?) = error("Unexpected sandbox creation")
                    override fun revision(workspaceId: String) = dao.getSandboxConfig(workspaceId)
                })
                test(
                    WorkspaceRepository(
                        dao,
                        manager,
                        RootfsInstaller(manager),
                        SettingsStore(dataStore, scope),
                        pool,
                        sessions
                    )
                )
            }
        } finally {
            job.cancelAndJoin()
        }
    }

    private class SwitchingDao(
        private var workspace: WorkspaceEntity,
        private val replacement: WorkspaceEntity? = null,
    ) : WorkspaceDAO {
        var reads = 0
            private set

        override suspend fun getById(id: String): WorkspaceEntity {
            reads++
            return workspace.also { if (replacement != null) workspace = replacement }
        }

        override fun listFlow() = flowOf(listOf(workspace))
        override suspend fun getAll() = listOf(workspace)
        override suspend fun insert(workspace: WorkspaceEntity) = error("Unexpected insert")
        override suspend fun updateName(id: String, name: String, updatedAt: Long) = error("Unexpected update")
        override suspend fun updateSsh(
            id: String,
            name: String,
            config: String,
            updatedAt: Long
        ) = error("Unexpected update")
        override suspend fun updateStorageMounts(
            id: String,
            mounts: String,
            updatedAt: Long
        ) = error("Unexpected update")
        override suspend fun updateToolApprovals(id: String, approvals: String, updatedAt: Long): Int {
            check(id == workspace.id)
            workspace = workspace.copy(toolApprovals = approvals, updatedAt = updatedAt)
            return 1
        }
        override suspend fun updateShellStatus(
            id: String,
            shellStatus: String,
            updatedAt: Long
        ) = error("Unexpected update")
        override suspend fun setShellCompatibilityMode(
            id: String,
            enabled: Boolean,
            updatedAt: Long
        ) = error("Unexpected update")
        override fun getSandboxId(id: String) = workspace.sandboxId
        override fun setSandboxId(id: String, sandboxId: String?) = error("Unexpected update")
        override fun getSandboxConfig(id: String) = workspace.sandboxConfig
        override fun updateSandbox(
            id: String,
            name: String,
            config: String,
            updatedAt: Long
        ) = error("Unexpected update")
        override fun deleteByIdBlocking(id: String) = error("Unexpected delete")
        override suspend fun deleteById(id: String) = error("Unexpected delete")
    }
}
