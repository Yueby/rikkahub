package me.rerere.rikkahub.utils

import me.rerere.rikkahub.enhancement.context.MAX_DOCUMENT_BYTES
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ChatUtilTest {
    @Test
    fun `documents and text mime types are allowed without reading the file`() {
        val notRead = { error("should not read the content") }

        assertTrue(isAllowedFileType("application/pdf", notRead))
        assertTrue(isAllowedFileType("text/x-kotlin", notRead))
    }

    @Test
    fun `other files are allowed only when the content is text`() {
        assertTrue(isAllowedFileType("application/octet-stream") { true })
        assertFalse(isAllowedFileType("application/octet-stream") { false })
    }

    @Test
    fun `missing MIME requires a valid text sample`() {
        assertTrue(isAllowedFileType("") { readUnknownTextAttachment("\u001B[31mred".byteInputStream()) != null })
        assertFalse(isAllowedFileType("") { readUnknownTextAttachment("a\u0000b".byteInputStream()) != null })
    }

    @Test
    fun `accepts UTF-8 ASCII CJK and CSV data`() {
        for (text in listOf("hello\r\nworld", "中文、日本語、한국어", "name,score\nAlice,42\n")) {
            val bytes = text.toByteArray()
            assertArrayEquals(bytes, readUnknownTextAttachment(bytes.inputStream()))
        }
    }

    @Test
    fun `accepts UTF-16 with a BOM and UTF-8 spanning the sample boundary`() {
        val utf16Be = "hello, 中文".toByteArray(Charsets.UTF_16)
        val utf16Le = byteArrayOf(0xff.toByte(), 0xfe.toByte()) + "hello, 中文".toByteArray(Charsets.UTF_16LE)
        val utf8 = ("a".repeat(8191) + "中").toByteArray()
        for (bytes in listOf(utf16Be, utf16Le, utf8)) {
            assertArrayEquals(bytes, readUnknownTextAttachment(bytes.inputStream()))
        }
        assertNull(readUnknownTextAttachment(utf8.copyOf(8192).inputStream()))
    }

    @Test
    fun `rejects binary NUL ELF PNG and ZIP data`() {
        val binary = listOf(
            "text\u0000text".toByteArray(),
            byteArrayOf(0x7f, 0x45, 0x4c, 0x46),
            byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a),
            byteArrayOf(0x50, 0x4b, 0x03, 0x04),
        )
        for (bytes in binary) {
            assertNull(readUnknownTextAttachment(bytes.inputStream()))
        }
    }

    @Test
    fun `enforces the document size cap from the stream`() {
        val bytes = ByteArray(MAX_DOCUMENT_BYTES.toInt() + 2) { 'a'.code.toByte() }
        assertArrayEquals(
            bytes.copyOf(MAX_DOCUMENT_BYTES.toInt()),
            readUnknownTextAttachment(bytes.inputStream(0, MAX_DOCUMENT_BYTES.toInt())),
        )
        val oversized = bytes.inputStream()
        assertNull(readUnknownTextAttachment(oversized))
        assertTrue(oversized.available() == 1)
    }
}
