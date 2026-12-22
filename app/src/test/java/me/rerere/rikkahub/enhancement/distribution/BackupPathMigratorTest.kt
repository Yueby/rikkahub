package me.rerere.rikkahub.enhancement.distribution

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import me.rerere.rikkahub.ui.pages.setting.deletableCustomChatFont
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy
import java.nio.file.Files

class BackupPathMigratorTest {
    private val old = "/data/user/0/me.rerere.rikkahub/files"
    private val target = "/data/user/10/me.rerere.rikkahub.ex/files"

    @Test
    fun migratesOnlyUnmarkedUpstreamDistributionDefaults() {
        val upstream = """{"webServerPort":8080,"webDavConfig":{"path":"rikkahub_backups"},"s3Config":{"path":"rikkahub_backups","bucket":"backup"}}"""
        val expected = """{"webServerPort":${ExDistributionConfig.DEFAULT_WEB_SERVER_PORT},"webDavConfig":{"path":"rikkahub_ex_backups"},"s3Config":{"path":"rikkahub_ex_backups","bucket":"backup"}}"""
        assertEquals(
            Json.parseToJsonElement(expected),
            Json.parseToJsonElement(BackupPathMigrator.rewriteSettingsPaths(upstream, target)),
        )
        val custom = """{"webServerPort":9999,"webDavConfig":{"path":"my_backups"},"s3Config":{"path":"custom"}}"""
        assertEquals(custom, BackupPathMigrator.rewriteSettingsPaths(custom, target))
        val emptyS3 = """{"s3Config":{"path":""}}"""
        assertEquals(emptyS3, BackupPathMigrator.rewriteSettingsPaths(emptyS3, target))
        val ex = """{"exDistribution":true,"webServerPort":8080,"webDavConfig":{"path":"rikkahub_backups"},"s3Config":{"path":"rikkahub_backups"}}"""
        assertEquals(ex, BackupPathMigrator.rewriteSettingsPaths(ex, target))
    }

    @Test
    fun migratesRowsInBoundedKeyOrderedBatchesIncludingUnchangedBatches() {
        val text = """[{"parts":[{"type":"text","text":"$old/note"}]}]"""
        val image = """[{"parts":[{"type":"image","url":"$old/a.jpg"}]}]"""
        val rows = (1L..121L).associateWithTo(sortedMapOf()) { if (it in 51L..100L) text else image }
        val pages = mutableListOf<Int>()
        val changed = mutableListOf<Long>()
        var inTransaction = false
        var committed = false
        var cursorOpen = false
        val db = proxy(SupportSQLiteDatabase::class.java) { method, args ->
            when (method) {
                "beginTransaction" -> { inTransaction = true; null }
                "setTransactionSuccessful" -> { committed = true; null }
                "endTransaction" -> { inTransaction = false; null }
                "query" -> {
                    assertTrue(inTransaction)
                    assertFalse(cursorOpen)
                    val sql = args[0] as String
                    val after = (args[1] as Array<*>).firstOrNull() as Long?
                    assertTrue(sql.contains("ORDER BY rowid LIMIT "))
                    if (after != null) assertTrue(sql.contains("rowid > ?"))
                    val limit = sql.substringAfter("LIMIT ").toInt()
                    val page = rows.entries.filter { after == null || it.key > after }.take(limit)
                    pages += page.size
                    var index = -1
                    cursorOpen = true
                    proxy(Cursor::class.java) { cursorMethod, _ ->
                        when (cursorMethod) {
                            "moveToNext" -> ++index < page.size
                            "getLong" -> page[index].key
                            "getString" -> page[index].value
                            "close" -> { cursorOpen = false; null }
                            else -> error("Unexpected cursor method $cursorMethod")
                        }
                    }
                }
                "execSQL" -> {
                    assertTrue(inTransaction)
                    assertFalse(cursorOpen)
                    assertEquals("UPDATE message_node SET messages = ? WHERE rowid = ?", args[0])
                    val values = args[1] as Array<*>
                    val id = values[1] as Long
                    rows[id] = values[0] as String
                    changed += id
                    null
                }
                else -> error("Unexpected database method $method")
            }
        }

        val targetDir = File("restore-test/files").absoluteFile
        assertEquals(71, BackupPathMigrator.migrateDatabase(db, targetDir))
        assertEquals(listOf(50, 50, 21, 0), pages)
        assertEquals((1L..50L).toList() + (101L..121L).toList(), changed)
        assertTrue(committed)
        assertFalse(inTransaction)
        assertTrue(rows.getValue(121L).contains("restore-test/files"))
        assertEquals(text, rows.getValue(51L))
    }

    @Test
    fun onlyRestoredFontFilesInsideImporterDirectoryCanBeDeleted() {
        val dir = Files.createTempDirectory("restored-font-test").toFile()
        try {
            val fonts = File(dir, "fonts").apply { mkdir() }
            val font = File(fonts, "chat_font.ttf").apply { writeText("test") }
            File(dir, "other.ttf").writeText("test")
            File(dir, "fonts-other").mkdir()
            File(dir, "fonts-other/other.ttf").writeText("test")
            assertEquals(font.canonicalFile, deletableCustomChatFont(dir, "fonts/chat_font.ttf"))
            assertNull(deletableCustomChatFont(dir, "fonts/../other.ttf"))
            assertNull(deletableCustomChatFont(dir, "fonts-other/other.ttf"))
            assertNull(deletableCustomChatFont(dir, "fonts"))
        } finally {
            dir.deleteRecursively()
        }
    }

    private fun <T> proxy(type: Class<T>, call: (String, Array<out Any?>) -> Any?): T =
        type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, method, args ->
            call(method.name, args.orEmpty())
        })!!

    @Test
    fun rewritesOnlyAttachmentPathsInMessages() {
        fun messages(attachmentDir: String) = """[{"parts":[
            {"type":"image","url":"file://$attachmentDir/upload/a.jpg"},
            {"type":"document","url":"file://$attachmentDir/upload/b.md"},
            {"type":"text","text":"See $old/upload/a.jpg","url":"file://$old/upload/a.jpg"},
            {"type":"audio","url":"https://example.com$old/upload/c.mp3"}
        ]}]"""
        val migrated = BackupPathMigrator.rewriteMessagePaths(messages(old), target)
        assertEquals(Json.parseToJsonElement(messages(target)), Json.parseToJsonElement(migrated))
        assertEquals(migrated, BackupPathMigrator.rewriteMessagePaths(migrated, target))
    }

    @Test
    fun rewritesOnlyKnownSettingsPaths() {
        fun settings(localDir: String) = """{
            "assistants":[{"background":"file://$localDir/background.png","systemPrompt":"$old/upload/a.jpg",
                "avatar":{"url":"file://$localDir/avatar.png"}}],
            "displaySetting":{"chatCustomFontPath":"$localDir/font.ttf","userAvatar":{"path":"$localDir/user.png"}},
            "providers":[{"baseUrl":"https://example.com$old","avatar":{"url":"file://$old/keep.png"}}],
            "lorebooks":[{"background":"file://$old/keep.png"}]
        }"""
        val legacy = "/data/data/me.rerere.rikkahub.ex/files"
        val migrated = BackupPathMigrator.rewriteSettingsPaths(settings(legacy), target)
        assertEquals(Json.parseToJsonElement(settings(target)), Json.parseToJsonElement(migrated))
    }
}
