package me.rerere.rikkahub.enhancement.extensions

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class ExtensionLogLevel { INFO, ERROR }

data class ExtensionLogEntry(
    val timestampMs: Long,
    val level: ExtensionLogLevel,
    val hook: String,
    val message: String,
)

object ExtensionLogStore {
    private val entries = mutableMapOf<String, ArrayDeque<ExtensionLogEntry>>()
    private val revision = MutableStateFlow(0L)
    val revisionFlow = revision.asStateFlow()

    @Synchronized
    fun append(extensionId: String, level: ExtensionLogLevel, hook: String, message: String) {
        val logs = entries.getOrPut(extensionId) { ArrayDeque() }
        if (logs.size == 50) logs.removeLast()
        logs.addFirst(ExtensionLogEntry(System.currentTimeMillis(), level, hook, message.take(500)))
        revision.value++
    }

    @Synchronized
    fun logsFor(extensionId: String): List<ExtensionLogEntry> = entries[extensionId]?.toList().orEmpty()

    @Synchronized
    fun clear(extensionId: String) {
        entries.remove(extensionId)
        revision.value++
    }

    @Synchronized
    fun clearAll() {
        entries.clear()
        revision.value++
    }
}
