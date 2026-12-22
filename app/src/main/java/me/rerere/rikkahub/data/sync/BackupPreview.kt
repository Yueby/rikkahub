package me.rerere.rikkahub.data.sync

import me.rerere.rikkahub.data.files.FileFolders
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStreamReader
import java.io.Reader
import java.util.zip.ZipEntry
import java.util.zip.ZipFile

data class BackupArchiveSummary(
    val hasSettings: Boolean,
    val hasDatabase: Boolean,
    val databaseSizeBytes: Long,
    val attachmentCount: Int,
    val assistantCount: Int?,
    val providerCount: Int?,
    val lorebookCount: Int?,
    val extensionCount: Int,
    val isExBackup: Boolean,
    internal val hasReadableSettings: Boolean = hasSettings,
)

data class LocalDataSnapshot(
    val assistantCount: Int,
    val providerCount: Int,
    val lorebookCount: Int,
    val extensionCount: Int,
)

private const val MAX_SETTINGS_BYTES = 16 * 1024 * 1024
private const val MAX_SETTINGS_DEPTH = 64

/** Reads archive metadata and bounded settings content without extracting files. */
fun inspectBackupArchive(archive: File): BackupArchiveSummary = ZipFile(archive).use { zip ->
    var settingsEntry: ZipEntry? = null
    var databaseEntry: ZipEntry? = null
    var attachmentCount = 0
    var extensionCount = 0

    for (entry in zip.entries()) {
        if (entry.isDirectory) continue
        val name = entry.name
        val parts = name.split('/')
        if ('\\' in name || '\u0000' in name || ':' in parts.first() ||
            parts.any { it.isBlank() || it == "." || it == ".." }
        ) {
            continue
        }

        when (name) {
            "settings.json" -> settingsEntry = entry
            DatabaseBackup.ARCHIVE_DATABASE -> databaseEntry = entry
            DatabaseBackup.WAL, DatabaseBackup.SHM -> Unit
            else -> if (isBackupAttachment(name)) {
                if (parts.size == 3 && parts.first() == FileFolders.EXTENSIONS && parts.last() == "package.json") {
                    extensionCount++
                } else {
                    attachmentCount++
                }
            }
        }
    }

    val settings = settingsEntry?.let { zip.readPreviewSettings(it) }
    BackupArchiveSummary(
        hasSettings = settingsEntry != null,
        hasDatabase = databaseEntry != null,
        databaseSizeBytes = databaseEntry?.size?.coerceAtLeast(0) ?: 0,
        attachmentCount = attachmentCount,
        assistantCount = settings?.assistants,
        providerCount = settings?.providers,
        lorebookCount = settings?.lorebooks,
        extensionCount = extensionCount,
        isExBackup = settings?.isExBackup == true,
        hasReadableSettings = settings != null,
    )
}

private fun isBackupAttachment(name: String): Boolean = try {
    BackupManager.isAttachment(name)
} catch (_: IllegalArgumentException) {
    false
}

private data class PreviewSettings(
    val assistants: Int?,
    val providers: Int?,
    val lorebooks: Int?,
    val isExBackup: Boolean,
)

private fun ZipFile.readPreviewSettings(entry: ZipEntry): PreviewSettings? {
    if (entry.size > MAX_SETTINGS_BYTES) return null
    return try {
        getInputStream(entry).use { input ->
            val bounded = object : FilterInputStream(input) {
                private var remaining = MAX_SETTINGS_BYTES

                override fun read(): Int = super.read().also {
                    if (it >= 0 && --remaining < 0) throw IOException("Settings exceed preview size limit")
                }

                override fun read(bytes: ByteArray, offset: Int, length: Int): Int {
                    val count = super.read(bytes, offset, minOf(length, remaining + 1))
                    if (count > remaining) throw IOException("Settings exceed preview size limit")
                    if (count > 0) remaining -= count
                    return count
                }
            }
            InputStreamReader(bounded, Charsets.UTF_8.newDecoder()).buffered().use {
                PreviewSettingsScanner(it).scan()
            }
        }
    } catch (_: IOException) {
        null
    } catch (_: IllegalArgumentException) {
        null
    } catch (_: StackOverflowError) {
        null
    } catch (_: OutOfMemoryError) {
        null
    }
}

private class PreviewSettingsScanner(private val reader: Reader) {
    private var current = reader.read()

    fun scan(): PreviewSettings {
        var assistants: Int? = null
        var providers: Int? = null
        var lorebooks: Int? = null
        var isExBackup = false
        whitespace()
        members('{', '}') {
            val key = string(captureLimit = "exDistribution".length)
            whitespace()
            expect(':')
            whitespace()
            val count = if (key == "assistants" || key == "providers" || key == "lorebooks") {
                if (current == '['.code) {
                    members('[', ']') { value(3) }
                } else {
                    value(2)
                    null
                }
            } else {
                val isTrue = current == 't'.code
                value(2)
                if (key == "exDistribution") isExBackup = isTrue
                null
            }
            when (key) {
                "assistants" -> assistants = count
                "providers" -> providers = count
                "lorebooks" -> lorebooks = count
                else -> Unit
            }
        }
        whitespace()
        require(current == -1)
        return PreviewSettings(assistants, providers, lorebooks, isExBackup)
    }

    private fun value(depth: Int) {
        require(depth <= MAX_SETTINGS_DEPTH)
        when (current) {
            '{'.code -> members('{', '}') {
                string()
                whitespace()
                expect(':')
                whitespace()
                value(depth + 1)
            }
            '['.code -> members('[', ']') { value(depth + 1) }
            '"'.code -> string()
            't'.code -> literal("true")
            'f'.code -> literal("false")
            'n'.code -> literal("null")
            else -> number()
        }
    }

    private inline fun members(open: Char, close: Char, member: () -> Unit): Int {
        expect(open)
        whitespace()
        var count = 0
        if (current != close.code) {
            while (true) {
                member()
                count++
                whitespace()
                if (!take(',')) break
                whitespace()
            }
        }
        expect(close)
        return count
    }

    private fun string(captureLimit: Int = 0): String? {
        expect('"')
        var captured = if (captureLimit > 0) StringBuilder(captureLimit) else null
        while (current != '"'.code) {
            require(current >= 0x20)
            val char = if (take('\\')) escapedChar() else current.toChar().also { advance() }
            captured?.let {
                if (it.length == captureLimit) captured = null else it.append(char)
            }
        }
        advance()
        return captured?.toString()
    }

    private fun escapedChar(): Char {
        val escape = current.toChar()
        advance()
        return when (escape) {
            '"', '\\', '/' -> escape
            'b' -> '\b'
            'f' -> '\u000C'
            'n' -> '\n'
            'r' -> '\r'
            't' -> '\t'
            'u' -> {
                var code = 0
                repeat(4) {
                    val digit = when (current) {
                        in '0'.code..'9'.code -> current - '0'.code
                        in 'a'.code..'f'.code -> current - 'a'.code + 10
                        in 'A'.code..'F'.code -> current - 'A'.code + 10
                        else -> throw IllegalArgumentException("Invalid JSON escape")
                    }
                    code = code * 16 + digit
                    advance()
                }
                code.toChar()
            }
            else -> throw IllegalArgumentException("Invalid JSON escape")
        }
    }

    private fun number() {
        take('-')
        if (!take('0')) digits()
        if (take('.')) digits()
        if (take('e') || take('E')) {
            if (!take('+')) take('-')
            digits()
        }
    }

    private fun digits() {
        require(current in '0'.code..'9'.code)
        do {
            advance()
        } while (current in '0'.code..'9'.code)
    }

    private fun literal(text: String) {
        for (char in text) expect(char)
    }

    private fun whitespace() {
        while (current == 0x20 || current == 0x09 || current == 0x0A || current == 0x0D) advance()
    }

    private fun expect(char: Char) {
        require(take(char))
    }

    private fun take(char: Char): Boolean {
        if (current != char.code) return false
        advance()
        return true
    }

    private fun advance() {
        current = reader.read()
    }
}
