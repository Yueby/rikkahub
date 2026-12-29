package me.rerere.rikkahub.utils

import java.util.concurrent.TimeUnit

/**
 * A simple thread-safe cache with expiration and optional least-recently-used eviction.
 * This is a lightweight alternative to Guava Cache to avoid concurrency issues.
 */
class SimpleCache<K, V>(
    private val expireAfterWriteMillis: Long,
    maxSize: Int = Int.MAX_VALUE,
) {
    private data class CacheEntry<V>(
        val value: V,
        val timestamp: Long = System.currentTimeMillis()
    ) {
        fun isExpired(expireAfterWriteMillis: Long): Boolean {
            return System.currentTimeMillis() - timestamp > expireAfterWriteMillis
        }
    }

    init {
        require(maxSize > 0)
    }

    private val cache = object : LinkedHashMap<K, CacheEntry<V>>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, CacheEntry<V>>): Boolean =
            size > maxSize
    }

    @Synchronized
    fun getIfPresent(key: K): V? {
        val entry = cache[key] ?: return null
        return if (entry.isExpired(expireAfterWriteMillis)) {
            cache.remove(key)
            null
        } else {
            entry.value
        }
    }

    @Synchronized
    fun put(key: K, value: V) {
        cache[key] = CacheEntry(value)
    }

    @Synchronized
    fun invalidate(key: K) {
        cache.remove(key)
    }

    @Synchronized
    fun invalidateAll() {
        cache.clear()
    }

    @Synchronized
    fun cleanUp() {
        cache.entries.removeIf { it.value.isExpired(expireAfterWriteMillis) }
    }

    @Synchronized
    fun size(): Int = cache.size

    companion object {
        fun <K, V> builder() = Builder<K, V>()
    }

    class Builder<K, V> {
        private var expireAfterWriteMillis: Long = Long.MAX_VALUE
        private var maxSize: Int = Int.MAX_VALUE

        fun expireAfterWrite(duration: Long, unit: TimeUnit): Builder<K, V> {
            expireAfterWriteMillis = unit.toMillis(duration)
            return this
        }

        fun maximumSize(size: Int): Builder<K, V> {
            maxSize = size
            return this
        }

        fun build(): SimpleCache<K, V> {
            return SimpleCache(expireAfterWriteMillis, maxSize)
        }
    }
}
