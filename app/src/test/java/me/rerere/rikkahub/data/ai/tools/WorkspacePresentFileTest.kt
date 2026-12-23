package me.rerere.rikkahub.data.ai.tools

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.db.dao.WorkspaceDAO
import me.rerere.rikkahub.data.db.entity.WorkspaceEntity
import me.rerere.rikkahub.data.model.SshWorkspaceSettings
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.rikkahub.data.repository.presentedFileRelativePath
import me.rerere.rikkahub.utils.JsonInstant
import me.rerere.workspace.RootfsInstaller
import me.rerere.workspace.WorkspaceLayout
import me.rerere.workspace.WorkspaceManager
import me.rerere.workspace.WorkspaceType
import me.rerere.workspace.ssh.SshConnectionPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class WorkspacePresentFileTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val local = WorkspaceEntity(id = "workspace-id", name = "Local", root = "local", createdAt = 0, updatedAt = 0)
    private val ssh = local.copy(
        type = WorkspaceType.SSH.name,
        sshConfig = JsonInstant.encodeToString(SshWorkspaceSettings(host = "new.example", username = "user", remoteDir = "/new")),
    )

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
                local.id, "report.txt", temp.newFolder(), expectedSourceKey = "local:${local.id}",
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
                    ssh.id, "report.txt", temp.newFolder(), expectedSourceKey = "ssh:old.example:22:user:/old",
                )
            }.exceptionOrNull()
            assertEquals("Workspace source changed since this file card was created", error?.message)
            assertEquals(1, dao.reads)
        }
    }

    private suspend fun withRepository(dao: WorkspaceDAO, test: suspend (WorkspaceRepository) -> Unit) {
        val manager = WorkspaceManager(temp.newFolder())
        manager.ensureWorkspace(local.root)
        File(manager.filesDir(local.root), "report.txt").writeText("original")
        val job = Job()
        val scope = CoroutineScope(job + Dispatchers.IO)
        val dataStore = PreferenceDataStoreFactory.create(scope = scope) { File(temp.root, "settings.preferences_pb") }
        try {
            SshConnectionPool().use { pool ->
                test(WorkspaceRepository(dao, manager, RootfsInstaller(manager), SettingsStore(dataStore, scope), pool))
            }
        } finally {
            job.cancelAndJoin()
        }
    }

    private class SwitchingDao(private var workspace: WorkspaceEntity, private val replacement: WorkspaceEntity) : WorkspaceDAO {
        var reads = 0
            private set

        override suspend fun getById(id: String): WorkspaceEntity {
            reads++
            return workspace.also { workspace = replacement }
        }

        override fun listFlow() = flowOf(listOf(workspace))
        override suspend fun getAll() = listOf(workspace)
        override suspend fun upsert(workspace: WorkspaceEntity) = error("Unexpected upsert")
        override suspend fun updateShellStatus(id: String, shellStatus: String, updatedAt: Long) = error("Unexpected update")
        override suspend fun setShellCompatibilityMode(id: String, enabled: Boolean, updatedAt: Long) = error("Unexpected update")
        override suspend fun deleteById(id: String) = error("Unexpected delete")
    }
}
