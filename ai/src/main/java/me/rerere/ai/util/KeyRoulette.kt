package me.rerere.ai.util

import android.content.Context
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.security.MessageDigest

interface KeyRoulette {
    /**
     * 从逗号/空白分隔的 key 列表里选一把。
     * 传入非空 [sessionId] 时按 (providerId, sessionId) 确定性粘性选 key，
     * 同一会话的每轮及多步工具调用始终命中同一把 key，避免按账号隔离的前缀缓存失效；
     * 若某把 key 遇到认证/限流/配额故障，调用 [markKeyFailed] 后同一会话将切换到下一把可用 key 并继续粘性保持。
     */
    fun next(keys: String, providerId: String = "", sessionId: String? = null): String

    fun markKeyFailed(keys: String, providerId: String, sessionId: String?, failedKey: String) {}

    companion object {
        fun default(): KeyRoulette = DefaultKeyRoulette()

        /**
         * LRU 轮询，持久化存储到 cacheDir/lru_key_roulette.json
         * 通过 providerId 区分同类型的多个 provider 实例，在 next() 调用时传入；
         * 传入非空 sessionId 时优先使用会话粘性选 key，保障提示词缓存命中
         */
        fun lru(context: Context): KeyRoulette = LruKeyRoulette(context)

        fun isKeyLevelFailureStatus(httpCode: Int): Boolean =
            httpCode == 401 || httpCode == 402 || httpCode == 403 || httpCode == 429
    }
}

private val SPLIT_KEY_REGEX = "[\\s,]+".toRegex() // 空格换行和逗号

private fun splitKey(key: String): List<String> {
    return key
        .split(SPLIT_KEY_REGEX)
        .map { it.trim() }
        .filter { it.isNotBlank() }
        .distinct()
}

private class StickyKeySelector(
    private val maxSessions: Int = 256,
) {
    private val offsets = object : LinkedHashMap<String, Int>(maxSessions, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Int>?): Boolean =
            size > maxSessions
    }

    fun select(keyList: List<String>, providerId: String, sessionId: String): String {
        if (keyList.size == 1) return keyList[0]
        val baseIndex = baseIndex(providerId, sessionId, keyList.size)
        val offset = synchronized(offsets) { offsets["$providerId|$sessionId"] ?: 0 }
        return keyList[Math.floorMod(baseIndex + offset, keyList.size)]
    }

    fun markFailed(keyList: List<String>, providerId: String, sessionId: String?, failedKey: String) {
        if (sessionId.isNullOrBlank() || failedKey.isBlank() || keyList.size <= 1) return
        val key = "$providerId|$sessionId"
        val baseIndex = baseIndex(providerId, sessionId, keyList.size)
        synchronized(offsets) {
            val currentOffset = offsets[key] ?: 0
            val currentSelected = keyList[Math.floorMod(baseIndex + currentOffset, keyList.size)]
            // 仅当 failedKey 仍是当前会话选中的 key 时才步进，防止并发失败把 2-key 池滚回原故障 key
            if (currentSelected == failedKey) {
                offsets[key] = currentOffset + 1
            }
        }
    }

    private fun baseIndex(providerId: String, sessionId: String, size: Int): Int {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$providerId|$sessionId".toByteArray(Charsets.UTF_8))
        val hash = ((digest[0].toInt() and 0xff) shl 24) or
            ((digest[1].toInt() and 0xff) shl 16) or
            ((digest[2].toInt() and 0xff) shl 8) or
            (digest[3].toInt() and 0xff)
        return Math.floorMod(hash, size)
    }
}

private class DefaultKeyRoulette : KeyRoulette {
    private val sticky = StickyKeySelector()

    override fun next(keys: String, providerId: String, sessionId: String?): String {
        val keyList = splitKey(keys)
        if (keyList.isEmpty()) return keys
        if (!sessionId.isNullOrBlank()) {
            return sticky.select(keyList, providerId, sessionId)
        }
        return keyList.random()
    }

    override fun markKeyFailed(keys: String, providerId: String, sessionId: String?, failedKey: String) {
        sticky.markFailed(splitKey(keys), providerId, sessionId, failedKey)
    }
}

private const val LRU_CACHE_FILE = "lru_key_roulette.json"
private const val EXPIRE_DURATION_MS = 24 * 60 * 60 * 1000L // 1 天

// 全局文件锁，防止多个 provider 实例并发读写同一文件
private object LruFileLock

// 文件结构: Map<providerId, Map<apiKey, lastUsedTimestamp>>
private typealias LruCache = Map<String, Map<String, Long>>

private class LruKeyRoulette(
    private val context: Context,
) : KeyRoulette {
    private val sticky = StickyKeySelector()

    override fun next(keys: String, providerId: String, sessionId: String?): String {
        val keyList = splitKey(keys)
        if (keyList.isEmpty()) return keys
        if (!sessionId.isNullOrBlank()) {
            return sticky.select(keyList, providerId, sessionId)
        }

        synchronized(LruFileLock) {
            val now = System.currentTimeMillis()
            val allCache = loadCache().toMutableMap()

            // 取本 provider 的记录，过滤掉已过期条目和不在当前 key 列表中的条目
            val providerCache = (allCache[providerId] ?: emptyMap())
                .filter { (k, lastUsed) -> k in keyList && now - lastUsed < EXPIRE_DURATION_MS }
                .toMutableMap()

            // 优先选从未使用的 key，否则选最久未使用的
            val selected = keyList.firstOrNull { it !in providerCache }
                ?: providerCache.minByOrNull { it.value }!!.key

            providerCache[selected] = now
            allCache[providerId] = providerCache

            // 清理整个 provider 条目均已过期的记录
            allCache.entries.removeIf { (id, cache) ->
                id != providerId && cache.values.all { now - it >= EXPIRE_DURATION_MS }
            }

            saveCache(allCache)
            return selected
        }
    }

    override fun markKeyFailed(keys: String, providerId: String, sessionId: String?, failedKey: String) {
        sticky.markFailed(splitKey(keys), providerId, sessionId, failedKey)
    }

    private fun loadCache(): LruCache {
        return try {
            val file = File(context.cacheDir, LRU_CACHE_FILE)
            if (!file.exists()) return emptyMap()
            Json.decodeFromString(file.readText())
        } catch (_: Exception) {
            emptyMap()
        }
    }

    private fun saveCache(cache: LruCache) {
        try {
            File(context.cacheDir, LRU_CACHE_FILE).writeText(Json.encodeToString(cache))
        } catch (_: Exception) {
        }
    }
}
