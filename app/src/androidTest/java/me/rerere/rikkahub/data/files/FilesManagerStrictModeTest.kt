package me.rerere.rikkahub.data.files

import android.os.StrictMode
import androidx.core.net.toFile
import androidx.core.net.toUri
import androidx.room.Room
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import me.rerere.rikkahub.AppScope
import me.rerere.rikkahub.data.db.AppDatabase
import me.rerere.rikkahub.data.repository.FilesRepository
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class FilesManagerStrictModeTest {
    private lateinit var database: AppDatabase
    private lateinit var appScope: AppScope
    private lateinit var filesManager: FilesManager
    private lateinit var sourceFile: File

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        database = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        appScope = AppScope()
        filesManager = FilesManager(
            context = context,
            repository = FilesRepository(database.managedFileDao()),
            appScope = appScope,
            documentReader = DocumentReader(context.cacheDir, context.filesDir),
        )
        sourceFile = File(context.cacheDir, "strict_mode_source_${System.nanoTime()}.bin").apply {
            writeBytes(ByteArray(3 * 1024 * 1024) { (it % 251).toByte() })
        }
    }

    @After
    fun tearDown() {
        sourceFile.delete()
        appScope.cancel()
        database.close()
    }

    @Test
    fun mainThreadCallsHaveZeroStrictModeDiskViolations() = runBlocking(Dispatchers.Main) {
        val previousPolicy = StrictMode.getThreadPolicy()
        StrictMode.setThreadPolicy(
            StrictMode.ThreadPolicy.Builder()
                .detectDiskReads()
                .detectDiskWrites()
                .penaltyDeath()
                .build()
        )
        try {
            val copiedUris = filesManager.createChatFilesByContents(listOf(sourceFile.toUri()))
            assertEquals(1, copiedUris.size)

            val longText = "strict-mode-paste\n".repeat(1_000)
            val document = filesManager.createChatTextFile(longText)
            assertEquals("pasted_text.txt", document.fileName)
            assertEquals("text/plain", document.mime)

            filesManager.deleteChatFiles(listOf(copiedUris.single(), document.url.toUri()))

            StrictMode.setThreadPolicy(previousPolicy)
            assertFalse(copiedUris.single().toFile().exists())
            assertFalse(document.url.toUri().toFile().exists())
            assertTrue(sourceFile.exists())
            assertArrayEquals(ByteArray(16) { (it % 251).toByte() }, sourceFile.readBytes().copyOf(16))
        } finally {
            StrictMode.setThreadPolicy(previousPolicy)
        }
    }
}
