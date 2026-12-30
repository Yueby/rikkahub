package me.rerere.rikkahub.data.files

import android.content.ContextWrapper
import android.net.TestUri
import android.net.Uri
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import me.rerere.ai.ui.UIMessagePart
import me.rerere.rikkahub.data.db.dao.ManagedFileDAO
import me.rerere.rikkahub.data.db.entity.ManagedFileEntity
import me.rerere.rikkahub.data.repository.FilesRepository
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.uuid.Uuid

class FilesManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `bulk deletion clears only unprotected document cache entries`() = runBlocking {
        val filesDir = tempFolder.newFolder("files")
        val manager = createTestFilesManager(filesDir, FakeManagedFileDAO(), this)
        val reader = DocumentReader(filesDir.resolve("cache"), filesDir)
        val upload = filesDir.resolve(FileFolders.UPLOAD).apply { mkdirs() }
        val removed = upload.resolve("removed.txt").apply { writeText("first") }
        val kept = upload.resolve("kept.txt").apply { writeText("first") }
        val timestamp = removed.lastModified()
        for (file in listOf(removed, kept)) reader.read(file, "text/plain", bounded = true)
        assertTrue(manager.deleteAll(FileFolders.UPLOAD, setOf(kept.name)))
        assertTrue(kept.exists())
        assertFalse(removed.exists())
        removed.writeText("other")
        assertTrue(removed.setLastModified(timestamp))
        assertEquals(DocumentContent.Text("other"), reader.read(removed, "text/plain", bounded = true))
    }

    @Test
    fun `createChatFilesByContents executes off caller thread and preserves copied bytes and uris`() {
        val callerDispatcher = Executors.newSingleThreadExecutor {
            Thread(
                it,
                "TestMainThread"
            )
        }.asCoroutineDispatcher()
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val filesDir = tempFolder.newFolder("files")
            val dao = FakeManagedFileDAO()
            val payload = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
            val sourceUri = TestUri("content://picker/media/photo.png", lastSegment = "photo.png")
            val ioThreadName = AtomicReference<String>()

            val manager = createTestFilesManager(
                filesDir = filesDir,
                dao = dao,
                appScope = appScope,
                resolveFileName = {
                    ioThreadName.set(Thread.currentThread().name)
                    "photo.png"
                },
                resolveMimeType = { "image/png" },
                openInputStream = {
                    assertNotEquals("TestMainThread", Thread.currentThread().name)
                    ByteArrayInputStream(payload)
                },
            )

            runBlocking(callerDispatcher) {
                val callerThread = Thread.currentThread().name
                val result = manager.createChatFilesByContents(listOf(sourceUri))

                assertEquals(callerThread, Thread.currentThread().name)
                assertNotEquals(callerThread, ioThreadName.get())
                assertEquals(1, result.size)

                val copiedFile = File(URI(result.single().toString()))
                assertTrue(copiedFile.exists())
                assertEquals(filesDir.resolve(FileFolders.UPLOAD).canonicalFile, copiedFile.parentFile?.canonicalFile)
                assertTrue(copiedFile.name.endsWith(".png"))
                assertArrayEquals(payload, copiedFile.readBytes())

                val tracked = withTimeout(5_000) { dao.awaitInsert() }
                assertEquals(FileFolders.UPLOAD, tracked.folder)
                assertEquals("${FileFolders.UPLOAD}/${copiedFile.name}", tracked.relativePath)
                assertEquals("photo.png", tracked.displayName)
                assertEquals("image/png", tracked.mimeType)
                assertEquals(payload.size.toLong(), tracked.sizeBytes)
            }
        } finally {
            appScope.cancel()
            callerDispatcher.close()
        }
    }

    @Test
    fun `createChatTextFile executes off caller thread and returns expected document`() {
        val callerDispatcher = Executors.newSingleThreadExecutor {
            Thread(
                it,
                "TestMainThread"
            )
        }.asCoroutineDispatcher()
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val filesDir = tempFolder.newFolder("files")
            val dao = FakeManagedFileDAO()
            val ioThreadName = AtomicReference<String>()
            val longText = "line-content\n".repeat(1_000)

            val manager = createTestFilesManager(
                filesDir = filesDir,
                dao = dao,
                appScope = appScope,
                buildFileName = { displayName, _ ->
                    ioThreadName.set(Thread.currentThread().name)
                    val ext = displayName?.substringAfterLast('.', "txt") ?: "txt"
                    "${Uuid.random()}.$ext"
                },
            )

            runBlocking(callerDispatcher) {
                val callerThread = Thread.currentThread().name
                val document = manager.createChatTextFile(longText)

                assertEquals(callerThread, Thread.currentThread().name)
                assertNotEquals(callerThread, ioThreadName.get())
                assertEquals("pasted_text.txt", document.fileName)
                assertEquals("text/plain", document.mime)
                assertTrue(document.url.startsWith("file:"))

                val writtenFile = File(URI(document.url))
                assertTrue(writtenFile.exists())
                assertEquals(longText, writtenFile.readText())
                assertEquals(
                    UIMessagePart.Document(
                        url = writtenFile.toURI().toString(),
                        fileName = "pasted_text.txt",
                        mime = "text/plain",
                    ),
                    document,
                )

                val tracked = withTimeout(5_000) { dao.awaitInsert() }
                assertEquals("${FileFolders.UPLOAD}/${writtenFile.name}", tracked.relativePath)
                assertEquals("pasted_text.txt", tracked.displayName)
                assertEquals("text/plain", tracked.mimeType)
            }
        } finally {
            appScope.cancel()
            callerDispatcher.close()
        }
    }

    @Test
    fun `cancelled clipboard import removes the copied file and its managed record`() = runBlocking {
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val filesDir = tempFolder.newFolder("files")
            val dao = FakeManagedFileDAO().apply { afterInsert = { awaitCancellation() } }
            val manager = createTestFilesManager(
                filesDir = filesDir,
                dao = dao,
                appScope = appScope,
                openInputStream = { ByteArrayInputStream(byteArrayOf(1, 2, 3)) },
            )
            val importing = launch {
                manager.createChatFilesByContents(listOf(TestUri("content://clipboard/photo.png", "photo.png")))
            }
            val tracked = withTimeout(5_000) { dao.awaitInsert() }
            val copied = filesDir.resolve(tracked.relativePath)
            assertTrue(copied.isFile)

            importing.cancelAndJoin()

            assertFalse(copied.exists())
            assertEquals(tracked.relativePath, withTimeout(5_000) { dao.awaitDeletePath() })
            assertNull(dao.getByPath(tracked.relativePath))
        } finally {
            appScope.cancel()
        }
    }

    @Test
    fun `deleteChatFiles executes off caller thread, ignores non-file uris, and cleans repository in appScope`() {
        val callerDispatcher = Executors.newSingleThreadExecutor {
            Thread(
                it,
                "TestMainThread"
            )
        }.asCoroutineDispatcher()
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val filesDir = tempFolder.newFolder("files")
            val uploadDir = filesDir.resolve(FileFolders.UPLOAD).apply { mkdirs() }
            val targetFile = uploadDir.resolve("sample.txt").apply { writeText("to-delete") }
            val relativePath = "${FileFolders.UPLOAD}/${targetFile.name}"
            val dao = FakeManagedFileDAO().apply {
                seed(
                    ManagedFileEntity(
                        id = 1L,
                        folder = FileFolders.UPLOAD,
                        relativePath = relativePath,
                        displayName = "sample.txt",
                        mimeType = "text/plain",
                        sizeBytes = targetFile.length(),
                        createdAt = 1L,
                        updatedAt = 1L,
                    )
                )
            }
            val ioThreadName = AtomicReference<String>()

            val manager = createTestFilesManager(
                filesDir = filesDir,
                dao = dao,
                appScope = appScope,
                uriToFile = { uri ->
                    ioThreadName.set(Thread.currentThread().name)
                    File(URI(uri.toString()))
                },
            )

            runBlocking(callerDispatcher) {
                val callerThread = Thread.currentThread().name
                manager.deleteChatFiles(
                    listOf(
                        TestUri(targetFile.toURI().toString()),
                        TestUri("https://example.com/remote.png"),
                    )
                )

                assertEquals(callerThread, Thread.currentThread().name)
                assertNotEquals(callerThread, ioThreadName.get())
                assertFalse(targetFile.exists())

                val deletedPath = withTimeout(5_000) { dao.awaitDeletePath() }
                assertEquals(relativePath, deletedPath)
            }
        } finally {
            appScope.cancel()
            callerDispatcher.close()
        }
    }

    private fun createTestFilesManager(
        filesDir: File,
        dao: ManagedFileDAO,
        appScope: CoroutineScope,
        uriToFile: (Uri) -> File = { File(URI(it.toString())) },
        resolveFileName: (Uri) -> String? = { null },
        resolveMimeType: (Uri) -> String? = { null },
        openInputStream: (Uri) -> ByteArrayInputStream? = { null },
        buildFileName: (String?, String?) -> String = { displayName, _ ->
            val ext = displayName?.substringAfterLast('.', "")?.takeIf { it.isNotBlank() && it != displayName } ?: "bin"
            "${Uuid.random()}.$ext"
        },
    ): FilesManager {
        val context = object : ContextWrapper(null) {
            override fun getFilesDir(): File = filesDir
        }
        return FilesManager(
            context = context,
            repository = FilesRepository(dao),
            appScope = appScope,
            ioDispatcher = Dispatchers.IO,
            fileToUri = { TestUri(it.toURI().toString(), lastSegment = it.name) },
            uriToFile = uriToFile,
            resolveFileName = resolveFileName,
            resolveMimeType = resolveMimeType,
            openInputStream = openInputStream,
            buildFileName = buildFileName,
            guessFileMimeType = { _, _ -> "application/octet-stream" },
            documentReader = DocumentReader(filesDir.resolve("cache"), filesDir),
        )
    }

    private class FakeManagedFileDAO : ManagedFileDAO {
        private val nextId = AtomicInteger(1)
        private val items = MutableStateFlow<List<ManagedFileEntity>>(emptyList())
        private val inserted = CompletableDeferred<ManagedFileEntity>()
        private val deletedPath = CompletableDeferred<String>()
        var afterInsert: suspend () -> Unit = {}

        fun seed(entity: ManagedFileEntity) {
            items.value = items.value + entity
        }

        suspend fun awaitInsert(): ManagedFileEntity = inserted.await()

        suspend fun awaitDeletePath(): String = deletedPath.await()

        override suspend fun insert(file: ManagedFileEntity): Long {
            val id = if (file.id > 0) file.id else nextId.getAndIncrement().toLong()
            val stored = file.copy(id = id)
            items.value = items.value.filterNot { it.relativePath == stored.relativePath } + stored
            inserted.complete(stored)
            afterInsert()
            return id
        }

        override suspend fun update(file: ManagedFileEntity) {
            items.value = items.value.map { if (it.id == file.id) file else it }
        }

        override suspend fun getById(id: Long): ManagedFileEntity? =
            items.value.firstOrNull { it.id == id }

        override suspend fun getByPath(relativePath: String): ManagedFileEntity? =
            items.value.firstOrNull { it.relativePath == relativePath }

        override fun listByFolder(folder: String): Flow<List<ManagedFileEntity>> =
            items.map { list -> list.filter { it.folder == folder } }

        override suspend fun deleteById(id: Long): Int {
            val before = items.value.size
            items.value = items.value.filterNot { it.id == id }
            return before - items.value.size
        }

        override suspend fun deleteByPath(relativePath: String): Int {
            val before = items.value.size
            items.value = items.value.filterNot { it.relativePath == relativePath }
            deletedPath.complete(relativePath)
            return before - items.value.size
        }

        override suspend fun deleteByFolder(folder: String): Int {
            val before = items.value.size
            items.value = items.value.filterNot { it.folder == folder }
            return before - items.value.size
        }
    }
}
