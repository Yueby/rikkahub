package me.rerere.rikkahub.data.sync

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.data.files.FileFolders
import me.rerere.rikkahub.enhancement.extensions.ExtensionManifest
import me.rerere.rikkahub.enhancement.extensions.PackageRecord
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class PendingRestoreTest {
    @get:Rule val temporary = TemporaryFolder()

    private fun restore() = PendingRestore(
        File(temporary.root, "restore"),
        database(),
        File(temporary.root, "files")
    )

    private fun database() = File(temporary.root, "databases/rikka_hub")

    private fun write(file: File, contents: String): File {
        file.parentFile!!.mkdirs()
        file.writeText(contents)
        return file
    }

    private fun stage(restore: PendingRestore): File = restore.createStagingDirectory().also {
        write(File(it, "payload/database/rikka_hub"), "new database")
        write(File(it, "payload/files/upload/photo"), "new photo")
        write(File(it, "settings.json"), "new settings")
        restore.publish(it)
    }

    @Test fun publishingDoesNotTouchLiveFiles() {
        write(database(), "old database")
        write(File(database().path + "-wal"), "old wal")
        stage(restore())
        assertEquals("old database", database().readText())
        assertEquals("old wal", File(database().path + "-wal").readText())
        assertFalse(File(temporary.root, "files/upload/photo").exists())
    }

    @Test fun installsStandaloneDatabaseAndDoesNotReplayOnLaterLaunches() = runBlocking {
        write(database(), "old database")
        listOf("-wal", "-shm", "-journal").forEach { write(File(database().path + it), "old") }
        stage(restore())
        val restored = restore().apply {
            assertEquals("new settings", it)
            assertEquals("new database", database().readText())
            assertEquals("new photo", File(temporary.root, "files/upload/photo").readText())
            listOf("-wal", "-shm", "-journal").forEach { suffix ->
                assertFalse(File(database().path + suffix).exists())
            }
        }
        assertTrue(restored)
        database().writeText("subsequent user changes")
        assertFalse(restore().apply { error("Settings must not be applied again") })
        assertEquals("subsequent user changes", database().readText())
    }

    @Test fun failedSettingsWriteRestoresOriginalDatabaseAndSidecarsAndCanRetry() = runBlocking {
        write(database(), "old database")
        write(File(database().path + "-wal"), "old wal")
        write(File(temporary.root, "files/upload/photo"), "old photo")
        stage(restore())
        try {
            restore().apply { throw IOException("Disk full") }
            error("Expected failure")
        } catch (_: RestoreFailedException) {
            assertEquals("old database", database().readText())
            assertEquals("old wal", File(database().path + "-wal").readText())
            assertEquals("old photo", File(temporary.root, "files/upload/photo").readText())
        }
        stage(restore())
        restore().apply { }
        assertEquals("new database", database().readText())
        assertFalse(File(database().path + "-wal").exists())
    }

    @Test fun failedInitialJournalWriteKeepsOriginalDataAndDoesNotBlockLaterLaunches() = runBlocking {
        write(database(), "old database")
        write(File(database().path + "-wal"), "old wal")
        write(File(temporary.root, "files/upload/photo"), "old photo")
        stage(restore())
        // Force a real I/O failure without relying on disk capacity or filesystem permissions.
        assertTrue(File(temporary.root, "restore/pending/journal.json.tmp").mkdir())

        try {
            restore().apply { error("Settings must not be applied without a journal") }
            error("Expected failure")
        } catch (e: RestoreFailedException) {
            assertTrue(e.cause is IOException)
        }

        assertEquals("old database", database().readText())
        assertEquals("old wal", File(database().path + "-wal").readText())
        assertEquals("old photo", File(temporary.root, "files/upload/photo").readText())
        assertFalse(File(temporary.root, "restore/pending").exists())
        val failed = File(temporary.root, "restore").listFiles()!!.single { it.name.startsWith("failed-") }
        assertEquals("new database", File(failed, "payload/database/rikka_hub").readText())
        assertFalse(restore().apply { error("Failed restore must not be replayed") })

        stage(restore())
        assertTrue(restore().apply { })
        assertEquals("new database", database().readText())
    }

    @Test fun invalidJournalAfterInterruptionKeepsOriginalsForRecovery() = runBlocking {
        write(database(), "old database")
        stage(restore())
        try {
            restore().apply { throw SimulatedProcessDeath() }
        } catch (_: SimulatedProcessDeath) {
            // The live database has been replaced, but the original is still needed for recovery.
        }
        val pending = File(temporary.root, "restore/pending")
        File(pending, "journal.json").writeText("invalid journal")

        try {
            restore().apply { error("Settings must not be applied with an invalid journal") }
            error("Expected failure")
        } catch (_: SerializationException) {
            // Startup must stop because the live files may already have been replaced.
        }

        assertTrue(pending.isDirectory)
        assertEquals("old database", File(pending, "originals/database/rikka_hub").readText())
        assertEquals("new database", database().readText())
    }

    @Test fun restartResumesInstallationInterruptedBeforeCommit() = runBlocking {
        write(database(), "old database")
        write(File(database().path + "-wal"), "old wal")
        stage(restore())
        try {
            // Error bypasses ordinary exception rollback, simulating process loss after file moves.
            restore().apply { throw SimulatedProcessDeath() }
        } catch (_: SimulatedProcessDeath) {
            assertTrue(File(temporary.root, "restore/pending").exists())
        }
        restore().apply { assertEquals("new settings", it) }
        assertEquals("new database", database().readText())
        assertFalse(File(database().path + "-wal").exists())
        assertFalse(File(temporary.root, "restore/pending").exists())
    }

    @Test fun beforeCommitFailureKeepsPendingAndRetriesCleanupOnNextLaunch() = runBlocking {
        write(database(), "old database")
        val contextState = write(File(temporary.root, "files/context_state/stale.json"), """{"stale":true}""")
        stage(restore())
        try {
            restore().apply(
                beforeCommit = { throw SimulatedProcessDeath() },
                restoreSettings = { assertEquals("new settings", it) },
            )
            error("Expected simulated process death")
        } catch (_: SimulatedProcessDeath) {
            assertTrue(File(temporary.root, "restore/pending").exists())
            assertTrue(contextState.exists())
        }

        val restored = restore().apply(
            beforeCommit = {
                assertTrue(contextState.parentFile!!.deleteRecursively())
            },
            restoreSettings = { assertEquals("new settings", it) },
        )
        assertTrue(restored)
        assertFalse(contextState.exists())
        assertFalse(File(temporary.root, "restore/pending").exists())
        assertEquals("new database", database().readText())
    }

    @Test fun filesOnlyRestoreLeavesDatabaseAndWalUntouched() = runBlocking {
        write(database(), "old database")
        write(File(database().path + "-wal"), "old wal")
        val restore = restore()
        val staging = restore.createStagingDirectory()
        write(File(staging, "payload/files/fonts/custom.ttf"), "font")
        restore.publish(staging)
        restore.apply { error("No settings in backup") }
        assertEquals("old database", database().readText())
        assertEquals("old wal", File(database().path + "-wal").readText())
        assertEquals("font", File(temporary.root, "files/fonts/custom.ttf").readText())
    }

    @Test fun restoreRevokesLocalImageSidecarsForRestoredPackagesAndKv() = runBlocking {
        val live = File(temporary.root, "files")
        val kv = live.resolve(FileFolders.EXTENSIONS_KV)
        val session = kv.resolve("sessions/${"a".repeat(64)}")
        val restored = listOf("restored-package", "restored-kv")
        val oldGrants = restored.flatMap { id ->
            listOf(kv, session).map { directory ->
                write(directory.resolve(".authorized-images-$id.json"), """["https://images.example.org/avatar"]""")
            }
        }
        val unrelated = write(session.resolve(".authorized-images-other-kit.json"), "[]")
        val localSessionKv = write(session.resolve("restored-kv.json"), "{}")
        for (sidecar in oldGrants) {
            assertFalse(isExBackupAttachment(FileFolders.EXTENSIONS_KV, sidecar.relativeTo(kv).invariantSeparatorsPath))
        }

        fun stage() {
            val restore = restore()
            val staging = restore.createStagingDirectory()
            val files = staging.resolve("payload/files")
            val record = PackageRecord(ExtensionManifest("restored-package", "Restored"), "// script", 1L)
            write(files.resolve("extensions/restored-package/package.json"), Json.encodeToString(record))
            write(files.resolve("extensions_kv/restored-kv.json"), "{}")
            write(staging.resolve("settings.json"), "new settings")
            disableRestoredExtensions(files, live)
            restore.publish(staging)
        }

        stage()
        assertTrue(oldGrants.all(File::isFile))
        try {
            restore().apply { throw IOException("Disk full") }
            error("Expected failed restore")
        } catch (_: RestoreFailedException) {
            assertTrue(oldGrants.all(File::isFile))
        }

        stage()
        try {
            restore().apply(beforeCommit = { throw SimulatedProcessDeath() }) { }
            error("Expected interrupted restore")
        } catch (_: SimulatedProcessDeath) {
            assertTrue(oldGrants.none(File::exists))
        }
        assertTrue(restore().apply { })
        assertTrue(oldGrants.none(File::exists))
        assertTrue(unrelated.isFile)
        assertTrue(localSessionKv.isFile)
    }

    @Test fun cannotReplaceAlreadyPendingRestore() {
        stage(restore())
        assertThrows(IllegalStateException::class.java) { restore().createStagingDirectory() }
    }

    @Test fun olderJournalRevokesLocalImageSidecarsAfterTheStagedKvWasMoved() = runBlocking {
        val relativeKv = "files/extensions_kv/restored-kv.json"
        val liveKv = write(temporary.root.resolve(relativeKv), "{}")
        val sidecar = write(liveKv.resolveSibling(".authorized-images-restored-kv.json"), "[]")
        val restore = restore()
        val staging = restore.createStagingDirectory()
        write(staging.resolve("journal.json"), """[{"path":"$relativeKv","install":true,"hadOriginal":false}]""")
        restore.publish(staging)

        assertTrue(restore.apply { error("No restored settings") })
        assertFalse(sidecar.exists())
        assertEquals("{}", liveKv.readText())
    }

    @Test fun rejectsArchiveTraversalPaths() {
        for (path in listOf("../database", "/absolute", "skills/../../database", "skills/..\\database")) {
            assertThrows(IllegalArgumentException::class.java) {
                PendingRestore.resolveInside(temporary.root, path)
            }
        }
    }

    private class SimulatedProcessDeath : Error()
}
