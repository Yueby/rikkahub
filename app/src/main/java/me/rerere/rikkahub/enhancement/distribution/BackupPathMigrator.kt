package me.rerere.rikkahub.enhancement.distribution

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.io.File

/**
 * Rewrites absolute `/files/` paths belonging to other RikkaHub package IDs
 * (for example `me.rerere.rikkahub` -> `me.rerere.rikkahub.ex` or `.ex.debug`)
 * when restoring backups across coexisting installations.
 */
object BackupPathMigrator {
    private const val MESSAGE_BATCH_SIZE = 50

    private val packageFilesDir = Regex(
        """^(file://)?/data/(?:user/\d+|data)/me\.rerere\.rikkahub(?:\.[A-Za-z0-9_]+)*/files/"""
    )
    private val mediaTypes = setOf("image", "document", "audio", "video")
    private val mediaFields = setOf("url", "path")

    fun rewriteMessagePaths(content: String, currentFilesDirPath: String): String =
        rewriteJson(content, currentFilesDirPath) { root, migratePath ->
            root.mapObjects { message ->
                message.update("parts") { rewriteParts(it, migratePath) }
            }
        }

    fun rewriteSettingsPaths(content: String, currentFilesDirPath: String): String =
        rewriteJson(content, currentFilesDirPath) { root, migratePath ->
            val settings = root as? JsonObject ?: return@rewriteJson root
            fun rewriteAvatar(avatar: JsonElement) =
                (avatar as? JsonObject)?.rewriteFields(mediaFields, migratePath) ?: avatar

            // Only follow the paths used by the settings and assistant models.
            settings.migrateDistributionDefaults()
                .rewriteFields(setOf("background", "chatCustomFontPath"), migratePath)
                .update("displaySetting") { display ->
                    (display as? JsonObject)?.update("chatCustomFontPath", migratePath)
                        ?.update("userAvatar", ::rewriteAvatar) ?: display
                }
                .update("userAvatar", ::rewriteAvatar)
                .update("avatar", ::rewriteAvatar)
                .update("assistants") { assistants ->
                    assistants.mapObjects { assistant ->
                        assistant.update("background", migratePath).update("avatar", ::rewriteAvatar)
                    }
                }
        }

    private fun JsonObject.migrateDistributionDefaults(): JsonObject {
        if (this["exDistribution"] == JsonPrimitive(true)) return this
        fun migrateBackupPrefix(config: JsonElement): JsonElement =
            (config as? JsonObject)?.update("path") {
                if (it == JsonPrimitive("rikkahub_backups")) {
                    JsonPrimitive(ExDistributionConfig.DEFAULT_BACKUP_PREFIX)
                } else {
                    it
                }
            } ?: config

        return update("webServerPort") {
            if (it == JsonPrimitive(8080)) JsonPrimitive(ExDistributionConfig.DEFAULT_WEB_SERVER_PORT) else it
        }.update("webDavConfig", ::migrateBackupPrefix)
            .update("s3Config", ::migrateBackupPrefix)
    }

    private fun rewriteParts(parts: JsonElement, migratePath: (JsonElement) -> JsonElement): JsonElement =
        parts.mapObjects { part ->
            val type = (part["type"] as? JsonPrimitive)?.content
            when {
                type in mediaTypes -> part.rewriteFields(mediaFields, migratePath)
                type == "tool" -> part.update("output") { rewriteParts(it, migratePath) }
                else -> part
            }
        }

    private fun rewriteJson(
        content: String,
        currentFilesDirPath: String,
        rewrite: (JsonElement, (JsonElement) -> JsonElement) -> JsonElement,
    ): String {
        val original = try {
            Json.parseToJsonElement(content)
        } catch (_: IllegalArgumentException) {
            return content
        }
        val target = currentFilesDirPath.replace('\\', '/').trimEnd('/') + "/"
        val updated = rewrite(original) { element ->
            val value = (element as? JsonPrimitive)?.takeIf { it.isString }?.content
            val prefix = value?.let(packageFilesDir::find)
            if (value == null || prefix == null) {
                element
            } else {
                JsonPrimitive(prefix.groupValues[1] + target + value.substring(prefix.value.length))
            }
        }
        return if (updated == original) content else updated.toString()
    }

    private fun JsonElement.mapObjects(transform: (JsonObject) -> JsonObject): JsonElement =
        if (this is JsonArray) {
            JsonArray(map { element ->
                (element as? JsonObject)?.let(transform) ?: element
            })
        } else {
            this
        }

    private fun JsonObject.update(key: String, transform: (JsonElement) -> JsonElement): JsonObject {
        val original = this[key] ?: return this
        val updated = transform(original)
        return if (updated == original) this else JsonObject(this + (key to updated))
    }

    private fun JsonObject.rewriteFields(
        fields: Set<String>,
        transform: (JsonElement) -> JsonElement,
    ): JsonObject = fields.fold(this) { result, field -> result.update(field, transform) }

    fun migrateDatabase(db: SupportSQLiteDatabase, currentFilesDir: File): Int {
        val targetPath = currentFilesDir.absolutePath
        var migrated = 0
        var lastRowId: Long? = null
        db.beginTransaction()
        try {
            while (true) {
                val afterRowId = lastRowId
                val updates = mutableListOf<Pair<Long, String>>()
                val condition = if (afterRowId == null) "" else " AND rowid > ?"
                val args = if (afterRowId == null) emptyArray<Any>() else arrayOf<Any>(afterRowId)
                db.query(
                    "SELECT rowid, messages FROM message_node WHERE messages LIKE '%me.rerere.rikkahub%/files/%'" +
                        "$condition ORDER BY rowid LIMIT $MESSAGE_BATCH_SIZE",
                    args,
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        val rowId = cursor.getLong(0)
                        lastRowId = rowId
                        val messages = cursor.getString(1) ?: continue
                        val rewritten = rewriteMessagePaths(messages, targetPath)
                        if (rewritten != messages) updates += rowId to rewritten
                    }
                }
                if (lastRowId == afterRowId) break
                for ((rowId, rewritten) in updates) {
                    db.execSQL("UPDATE message_node SET messages = ? WHERE rowid = ?", arrayOf<Any>(rewritten, rowId))
                    migrated++
                }
            }
            db.setTransactionSuccessful()
        } finally {
            db.endTransaction()
        }
        return migrated
    }
}
