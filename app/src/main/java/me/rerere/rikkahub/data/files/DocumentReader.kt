package me.rerere.rikkahub.data.files

import me.rerere.ai.ui.UIMessagePart
import me.rerere.document.DocxParser
import me.rerere.document.EpubParser
import me.rerere.document.PdfParser
import me.rerere.document.PptxParser
import me.rerere.rikkahub.enhancement.context.MAX_DOCUMENT_BYTES
import me.rerere.rikkahub.enhancement.context.forgetBoundedDocuments
import me.rerere.rikkahub.enhancement.context.managedAttachment
import me.rerere.rikkahub.enhancement.context.readBoundedCached
import java.io.File
import java.io.InputStream
import java.nio.charset.Charset
import java.security.MessageDigest

private const val MIME_PDF = "application/pdf"
private const val MIME_DOCX = "application/vnd.openxmlformats-officedocument.wordprocessingml.document"
private const val MIME_PPTX = "application/vnd.openxmlformats-officedocument.presentationml.presentation"
private const val MIME_EPUB = "application/epub+zip"

/** 附件转成文字的结果 */
sealed interface DocumentContent {
    data class Text(val text: String) : DocumentContent

    /** 读不出文字，[reason] 直接给模型看 */
    data class Unreadable(val reason: String) : DocumentContent
}

/** 附件在对话里的短 ID；只由存储的文件名决定，不随消息增删变化 */
val UIMessagePart.Document.shortId: String
    get() = sha256(url.substringAfterLast('/')).take(8)

/**
 * 把附件转成文字。
 *
 * 历史里的附件在每次请求、每次工具调用后都会重新读取，解析结果存在 [cacheDir] 里，同一个文件只解析一次。
 */
class DocumentReader(cacheDir: File, private val filesDir: File) {
    private val dir = cacheDir.resolve("document_text")

    fun read(document: UIMessagePart.Document, bounded: Boolean = false): DocumentContent {
        val file = managedAttachment(document.url, filesDir, FileFolders.UPLOAD)
            ?: return DocumentContent.Unreadable("[ERROR, unauthorized attachment path]")
        return read(file, document.mime, document.fileName, bounded)
    }

    internal fun read(
        file: File,
        mime: String,
        displayName: String = file.name,
        bounded: Boolean = false,
    ): DocumentContent {
        if (!file.isFile) return DocumentContent.Unreadable("[ERROR, file not found: $displayName]")
        if (file.length() > MAX_DOCUMENT_BYTES) {
            return DocumentContent.Unreadable("[ERROR, 文件超过 5 MB 无法直接读取: $displayName]")
        }
        // 用 runCatching：解析大文件时可能抛 OutOfMemoryError，不能让整个请求跟着失败
        return runCatching {
            // 只有不支持按需读取的提示词才使用首尾截断缓存，分页与搜索始终读取完整解析结果。
            if (bounded) {
                readBoundedCached(file, mime, displayName, ::parse)
            } else {
                parse(file, mime)
            }
        }.fold(
            onSuccess = { DocumentContent.Text(it) },
            onFailure = {
                val reason = if (it is BinaryDocumentException) {
                    "this file format cannot be read as text"
                } else {
                    "failed to read file"
                }
                DocumentContent.Unreadable("[ERROR, $reason: $displayName]")
            },
        )
    }

    private class BinaryDocumentException : Exception()

    private fun parse(file: File, mime: String): String = when (mime) {
        MIME_PDF -> cached(file, mime) { PdfParser.parserPdf(file) }
        MIME_DOCX -> cached(file, mime) { DocxParser.parse(file) }
        MIME_PPTX -> cached(file, mime) { PptxParser.parse(file) }
        MIME_EPUB -> cached(file, mime) { EpubParser.parse(file) }
        else -> readPlainText(file) ?: throw BinaryDocumentException()
    }

    /** 删除这些附件的解析缓存。附件被删除时要调用，否则正文还会留在磁盘上 */
    fun forget(files: Collection<File>) {
        if (files.isEmpty()) return
        forgetBoundedDocuments(files)
        if (!dir.isDirectory) return
        val prefixes = files.mapTo(HashSet()) { it.cachePrefix() }
        dir.listFiles { cache -> cache.name.substringBefore('_') in prefixes }?.forEach { it.delete() }
    }

    /** 二进制文件（xlsx、doc、xls 等没有解析器的格式）返回 null，当文本读出来只会是乱码 */
    private fun readPlainText(file: File): String? {
        val charset = file.inputStream().use { detectTextCharset(it) } ?: return null
        return file.readText(charset)
    }

    private fun cached(file: File, mime: String, parse: () -> String): String {
        val key = sha256("$VERSION|$mime|${file.absolutePath}|${file.lastModified()}|${file.length()}")
        // 前缀只由附件的文件名决定，删除附件时靠它找到对应的缓存
        val target = dir.resolve("${file.cachePrefix()}_$key.txt")
        runCatching {
            if (target.isFile) {
                target.setLastModified(System.currentTimeMillis())
                return target.readText()
            }
        }
        val text = parse()
        // 部分解析器失败时不抛异常，而是返回一句错误说明；不缓存，下次还能重试
        if (!text.startsWith("Error parsing ")) runCatching { write(target, text) }
        // 解析期间附件可能已经被删除，那次清理时缓存还没写出来
        if (!file.exists()) forget(listOf(file))
        return text
    }

    private fun File.cachePrefix(): String = sha256(name).take(16)

    private fun write(target: File, text: String) {
        dir.mkdirs()
        // 先写临时文件再重命名，避免并发请求读到写了一半的缓存
        val temp = File.createTempFile("tmp_", ".part", dir)
        try {
            temp.writeText(text)
            temp.renameTo(target)
        } finally {
            temp.delete()
        }
        trim()
    }

    private fun trim() {
        val files = dir.listFiles { file -> file.extension == "txt" } ?: return
        var total = files.sumOf { it.length() }
        for (file in files.sortedBy { it.lastModified() }) {
            if (total <= MAX_TOTAL_BYTES) break
            val size = file.length()
            if (file.delete()) total -= size
        }
    }

    private companion object {
        // 解析逻辑变化时递增，让旧缓存失效
        const val VERSION = 1
        const val MAX_TOTAL_BYTES = 64L * 1024 * 1024
    }
}

private const val TEXT_CHECK_BYTES = 8 * 1024

/** 按开头的内容判断文本编码，二进制内容返回 null */
internal fun detectTextCharset(input: InputStream): Charset? {
    val head = ByteArray(TEXT_CHECK_BYTES)
    var size = 0
    while (size < head.size) {
        val count = input.read(head, size, head.size - size)
        if (count < 0) break
        size += count
    }
    // UTF-16 文本里也有大量 0 字节，要先按 BOM 认出来
    if (size >= 2) {
        val bom = ((head[0].toInt() and 0xFF) shl 8) or (head[1].toInt() and 0xFF)
        if (bom == 0xFFFE || bom == 0xFEFF) return Charsets.UTF_16
    }
    var controls = 0
    for (i in 0 until size) {
        when (head[i].toInt()) {
            0 -> return null
            // 除去 \b \t \n \v \f \r 和终端日志里的 ESC
            in 1..7, in 14..26, in 28..31 -> controls++
        }
    }
    // 文本里偶尔会有控制字符；压缩数据里各种字节均匀分布，控制字符约占 9%
    return if (controls * 50 > size) null else Charsets.UTF_8
}

private fun sha256(input: String): String =
    MessageDigest.getInstance("SHA-256")
        .digest(input.toByteArray())
        .joinToString("") { "%02x".format(it) }
