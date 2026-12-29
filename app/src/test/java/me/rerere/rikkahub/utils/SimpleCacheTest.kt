package me.rerere.rikkahub.utils

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SimpleCacheTest {
    @Test
    fun maximumSizeEvictsLeastRecentlyUsedEntry() {
        val cache = SimpleCache.builder<String, Int>().maximumSize(2).build()
        cache.put("recent", 1)
        cache.put("old", 2)
        assertEquals(1, cache.getIfPresent("recent"))

        cache.put("new", 3)

        assertEquals(2, cache.size())
        assertNull(cache.getIfPresent("old"))
        assertEquals(1, cache.getIfPresent("recent"))
        assertEquals(3, cache.getIfPresent("new"))
    }
}
