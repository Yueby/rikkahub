package me.rerere.rikkahub.data.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class BackupPreviewTest {
    @get:Rule
    val temporaryFolder = TemporaryFolder()

    @Test
    fun readsFullExBackupWithoutDecodingSettingsModels() {
        val summary = inspect(
            "settings.json" to """{"exDistribution":true,"assistants":[{},{}],"providers":[{}],"lorebooks":[{}]}""",
            DatabaseBackup.ARCHIVE_DATABASE to "database",
            "extensions/demo/package.json" to "{}",
            "upload/photo.png" to "image",
        )

        assertTrue(summary.hasSettings)
        assertTrue(summary.hasReadableSettings)
        assertTrue(summary.isExBackup)
        assertTrue(summary.hasDatabase)
        assertEquals(8L, summary.databaseSizeBytes)
        assertEquals(2, summary.assistantCount)
        assertEquals(1, summary.providerCount)
        assertEquals(1, summary.lorebookCount)
        assertEquals(1, summary.extensionCount)
        assertEquals(1, summary.attachmentCount)
    }

    @Test
    fun readsOfficialBackupWithMissingAndUnexpectedFields() {
        val summary = inspect("settings.json" to """{"assistants":[],"providers":{}}""")

        assertTrue(summary.hasSettings)
        assertTrue(summary.hasReadableSettings)
        assertFalse(summary.isExBackup)
        assertFalse(summary.hasDatabase)
        assertEquals(0L, summary.databaseSizeBytes)
        assertEquals(0, summary.assistantCount)
        assertNull(summary.providerCount)
        assertNull(summary.lorebookCount)
    }

    @Test
    fun stillReportsDatabaseWhenSettingsAreMissing() {
        val summary = inspect(DatabaseBackup.ARCHIVE_DATABASE to "db")

        assertFalse(summary.hasSettings)
        assertFalse(summary.hasReadableSettings)
        assertTrue(summary.hasDatabase)
        assertNull(summary.assistantCount)
        assertNull(summary.providerCount)
        assertNull(summary.lorebookCount)
    }

    @Test
    fun stillCountsFilesWhenSettingsAreMalformed() {
        val summary = inspect("settings.json" to "{", "upload/file.txt" to "data")

        assertTrue(summary.hasSettings)
        assertFalse(summary.hasReadableSettings)
        assertFalse(summary.isExBackup)
        assertNull(summary.assistantCount)
        assertEquals(1, summary.attachmentCount)
    }

    @Test
    fun skipsOversizedSettings() {
        val oversized = """{"assistants":[]}""" + " ".repeat(16 * 1024 * 1024)
        val summary = inspect("settings.json" to oversized)

        assertTrue(summary.hasSettings)
        assertFalse(summary.hasReadableSettings)
        assertNull(summary.assistantCount)
    }

    @Test
    fun skipsDeeplyNestedUnknownFields() {
        val nested = "[".repeat(512) + "0" + "]".repeat(512)
        val summary = inspect("settings.json" to """{"assistants":[{}],"ignored":$nested}""")

        assertTrue(summary.hasSettings)
        assertFalse(summary.hasReadableSettings)
        assertNull(summary.assistantCount)
    }

    @Test
    fun countsLargeArraysAndSkipsLargeStringsWithoutBuildingAJsonTree() {
        val array = """{"nested":[1,2]},""".repeat(250_000) + "null"
        val largeString = "x".repeat(8 * 1024 * 1024)
        val summary = inspect(
            "settings.json" to
                """{"ignored":"$largeString","assist\u0061nts":[$array],"providers":[],"exDistribution":"true"}""",
        )

        assertTrue(summary.hasReadableSettings)
        assertEquals(250_001, summary.assistantCount)
        assertEquals(0, summary.providerCount)
        assertFalse(summary.isExBackup)
    }

    @Test
    fun countsRestorableAttachmentsAndExtensionsSeparately() {
        val summary = inspect(
            "extensions/one/package.json" to "{}",
            "extensions/two/package.json" to "{}",
            "extensions/../package.json" to "{}",
            "extensions/one/nested/package.json" to "{}",
            "upload/" to "",
            "upload/file.txt" to "file",
            "skills/example/SKILL.md" to "skill",
            "upload/../settings.json" to "{}",
            "/upload/absolute.txt" to "file",
            "upload/back\\slash.txt" to "file",
            "unknown/file.txt" to "file",
            DatabaseBackup.WAL to "wal",
            DatabaseBackup.SHM to "shm",
        )

        assertFalse(summary.hasSettings)
        assertFalse(summary.hasDatabase)
        assertEquals(2, summary.extensionCount)
        assertEquals(2, summary.attachmentCount)
    }

    private fun inspect(vararg entries: Pair<String, String>): BackupArchiveSummary {
        val archive = temporaryFolder.newFile("backup.zip")
        ZipOutputStream(archive.outputStream()).use { zip ->
            for ((name, content) in entries) {
                zip.putNextEntry(ZipEntry(name))
                zip.write(content.toByteArray(Charsets.UTF_8))
                zip.closeEntry()
            }
        }
        return inspectBackupArchive(archive)
    }
}
