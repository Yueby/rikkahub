package me.rerere.rikkahub.enhancement.context

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.uuid.Uuid

internal const val MAX_OCR_CHARS = 16_000

internal fun String.isSuccessfulOcr(): Boolean =
    startsWith("<image_file_ocr>") && !substringAfter("<image_file_ocr>").trimStart().startsWith("[ERROR,")

internal class TurnOcrFreeze {
    private class Turn {
        val lock = Mutex()
        val texts = mutableMapOf<String, String>()
    }

    private val turns = object : LinkedHashMap<Uuid, Turn>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Uuid, Turn>?) = size > 32
    }

    suspend fun get(turnId: Uuid?, url: String, recognize: suspend () -> String): String {
        if (turnId == null) return recognize()
        val turn = synchronized(turns) { turns.getOrPut(turnId, ::Turn) }
        return turn.lock.withLock {
            turn.texts[url] ?: recognize().let { result ->
                if (!result.isSuccessfulOcr()) {
                    result
                } else {
                    result.take(MAX_OCR_CHARS).also { turn.texts[url] = it }
                }
            }
        }
    }
}
