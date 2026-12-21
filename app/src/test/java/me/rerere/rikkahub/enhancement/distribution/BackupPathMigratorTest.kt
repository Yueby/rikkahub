package me.rerere.rikkahub.enhancement.distribution

import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class BackupPathMigratorTest {
    private val old = "/data/user/0/me.rerere.rikkahub/files"
    private val target = "/data/user/10/me.rerere.rikkahub.ex/files"

    @Test
    fun migratesOnlyUnmarkedUpstreamDistributionDefaults() {
        val upstream = """{"webServerPort":8080,"webDavConfig":{"path":"rikkahub_backups"}}"""
        val expected = """{"webServerPort":${ExDistributionConfig.DEFAULT_WEB_SERVER_PORT},"webDavConfig":{"path":"rikkahub_ex_backups"}}"""
        assertEquals(
            Json.parseToJsonElement(expected),
            Json.parseToJsonElement(BackupPathMigrator.rewriteSettingsPaths(upstream, target)),
        )
        val custom = """{"webServerPort":9999,"webDavConfig":{"path":"my_backups"}}"""
        assertEquals(custom, BackupPathMigrator.rewriteSettingsPaths(custom, target))
        val ex = """{"exDistribution":true,"webServerPort":8080,"webDavConfig":{"path":"rikkahub_backups"}}"""
        assertEquals(ex, BackupPathMigrator.rewriteSettingsPaths(ex, target))
    }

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
