package me.rerere.rikkahub.enhancement.context

import java.io.File
import java.net.URI

const val MAX_DOCUMENT_BYTES = 5L * 1024 * 1024
const val MAX_DOCUMENT_PROMPT_CHARS = 64_000

private data class DocumentKey(val path: String, val lastModified: Long, val length: Long, val mime: String)

private val documents = object : LinkedHashMap<DocumentKey, String>(64, 0.75f, true) {
    override fun removeEldestEntry(eldest: MutableMap.MutableEntry<DocumentKey, String>?) = size > 64
}

internal fun forgetBoundedDocuments(files: Collection<File>) {
    val names = files.mapTo(HashSet()) { it.name }
    synchronized(documents) { documents.keys.removeAll { File(it.path).name in names } }
}

fun readBoundedCached(file: File, mime: String, fileName: String, parse: (File, String) -> String): String {
    if (!file.isFile) return "[ERROR, file not found: $fileName]"
    val length = file.length()
    if (length > MAX_DOCUMENT_BYTES) return "[ERROR, 文件超过 5 MB 无法直接读取: $fileName]"
    val key = DocumentKey(file.canonicalPath, file.lastModified(), length, mime)
    synchronized(documents) { documents[key] }?.let { return it }
    val text = truncateHeadTail(parse(file, mime), MAX_DOCUMENT_PROMPT_CHARS)
    if (file.lastModified() == key.lastModified && file.length() == key.length) {
        synchronized(documents) { documents[key] = text }
    }
    return text
}

/**
 * 估算本地文档附件展开后的字符数：优先返回解析缓存中的精确长度，未命中缓存时退回有界文件大小。
 */
internal fun cachedDocumentChars(url: String, mime: String): Long {
    val file = runCatching {
        val uri = URI(url)
        if (uri.scheme.equals("file", ignoreCase = true)) File(uri) else null
    }.getOrNull() ?: return 0L
    if (!file.isFile) return 0L
    val length = file.length()
    val canonical =
        runCatching { file.canonicalPath }.getOrNull() ?: return length.coerceAtMost(MAX_DOCUMENT_PROMPT_CHARS.toLong())
    val key = DocumentKey(canonical, file.lastModified(), length, mime)
    synchronized(documents) { documents[key] }?.let { return it.length.toLong() }
    return length.coerceAtMost(MAX_DOCUMENT_PROMPT_CHARS.toLong())
}
