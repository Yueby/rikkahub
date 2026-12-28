package me.rerere.rikkahub.data.ai.tools

import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.repository.WorkspaceRepository
import me.rerere.workspace.RootfsInstaller
import me.rerere.workspace.WorkspaceManager
import me.rerere.workspace.WorkspaceStorageArea
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeNotNull
import org.junit.Test
import org.koin.core.context.GlobalContext
import java.io.File
import java.net.MalformedURLException
import java.nio.file.Files
import java.util.UUID
import kotlin.io.path.ExperimentalPathApi
import kotlin.io.path.deleteRecursively

class LocalWorkspaceFileTest {
    @OptIn(ExperimentalPathApi::class)
    @Test
    fun cleaningAbandonedRootfsStagingDoesNotFollowDirectoryLinks() {
        val cache = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
        val base = Files.createTempDirectory(cache.toPath(), "rootfs-cleanup")
        try {
            val manager = WorkspaceManager(base.toFile())
            val root = "cleanup-test"
            manager.ensureWorkspace(root)
            val staging = File(manager.tempDir(root), "rootfs-staging").apply { mkdirs() }
            val folders = listOf(manager.linuxDir(root), manager.filesDir(root), base.resolve("outside").toFile())
            val files = folders.mapIndexed { index, folder ->
                folder.mkdirs()
                Files.createSymbolicLink(staging.toPath().resolve("link-$index"), folder.toPath())
                File(folder, "keep.txt").apply { writeText("keep-$index") }
            }
            // 仅走安装前的清理，用无协议地址终止下载，不需要网络。
            assertThrows(MalformedURLException::class.java) {
                RootfsInstaller(manager).install(root, "invalid.tar.gz")
            }
            assertFalse(staging.exists())
            files.forEachIndexed { index, file -> assertEquals("keep-$index", file.readText()) }
        } finally {
            base.deleteRecursively()
        }
    }

    // Opt in with -e localWorkspaceName <name> on a device with a disposable installed rootfs.
    @Test
    fun writeReadEditAndReadBack() = runBlocking {
        val name = InstrumentationRegistry.getArguments().getString("localWorkspaceName")
        assumeNotNull(name)
        val repo = GlobalContext.get().get<WorkspaceRepository>()
        val entity = repo.listFlow().first().single { it.name == name && it.type == "LOCAL" && it.shellStatus == "READY" }
        val target = BoundWorkspace(entity, checkNotNull(repo.layout(entity.id)))
        val tools = createWorkspaceTools(listOf(target), repo).associateBy { it.name }
        val file = "roundtrip-${UUID.randomUUID()}.txt"
        val path = "/workspace/$file"
        val original = "雾港夜志\n渡船清晨出发\n灯塔亮着\n"
        suspend fun readBack(): String {
            val read = tools.getValue("workspace_read_file").execute(buildJsonObject {
                put("workspace", target.label)
                put("path", path)
            }).single() as UIMessagePart.Text
            return Json.parseToJsonElement(read.text).jsonObject.getValue("text").jsonPrimitive.content
        }
        try {
            val written = tools.getValue("workspace_write_file").execute(buildJsonObject {
                put("workspace", target.label)
                put("path", path)
                put("text", original)
                put("overwrite", false)
            }).single() as UIMessagePart.Text
            assertTrue(written.text.contains(file))
            assertEquals(original, readBack())
            val edited = tools.getValue("workspace_edit_file").execute(buildJsonObject {
                put("workspace", target.label)
                put("path", path)
                put("old_text", "清晨")
                put("new_text", "黄昏")
            }).single() as UIMessagePart.Text
            assertTrue(edited.metadata?.get("diff").toString().contains("+渡船黄昏出发"))
            assertEquals(original.replace("清晨", "黄昏"), readBack())
        } finally {
            repo.deleteFile(entity.id, WorkspaceStorageArea.FILES, file, recursive = false)
        }
    }
}
