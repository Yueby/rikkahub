package me.rerere.rikkahub.enhancement.cards

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest

internal data class CardKey(val messagePart: String, val pieceIndex: Int, val contentHash: String) {
    /** Message node id parsed from `$conversationId:$nodeId:$messageId:$partIndex` when present. */
    val nodeId: String?
        get() = messagePart.split(':').getOrNull(1)?.takeIf { it.isNotEmpty() }

    companion object {
        fun of(messagePart: String, pieceIndex: Int, html: String): CardKey {
            val hash = MessageDigest.getInstance("SHA-256").digest(html.toByteArray())
                .joinToString("") { "%02x".format(it) }
            return CardKey(messagePart, pieceIndex, hash)
        }
    }
}

internal class CardLoadScheduler {
    private val mutex = Mutex()

    suspend fun awaitMount() {
        mutex.withLock { withFrameNanos { } }
    }
}

internal class CardPoolManager {
    private val order = LinkedHashSet<CardKey>()
    private val candidates = LinkedHashMap<CardKey, Int>()
    private val active = mutableStateMapOf<CardKey, Any>()
    private val mounted = mutableMapOf<CardKey, () -> Unit>()
    private val heights = LinkedHashMap<CardKey, Int>(32, 0.75f, true)

    fun isActive(key: CardKey): Boolean = activationOf(key) != null

    fun activationOf(key: CardKey): Any? = active[key]

    fun registerCandidate(key: CardKey, depth: Int): Boolean = candidates.put(key, depth) != depth

    fun unregisterCandidate(key: CardKey) {
        candidates.remove(key)
        release(key)
    }

    fun reconcileVisible(visibleNodeIds: Set<String>, limit: Int) {
        val desired = candidates.entries.toList().asReversed()
            .filter { (key, _) -> visibleNodeIds.isEmpty() || key.nodeId in visibleNodeIds }
            .sortedBy { it.value }
            .take(limit.coerceIn(1, 4))
            .mapTo(LinkedHashSet()) { it.key }
        order.filter { it !in desired }
            .sortedBy { it.nodeId in visibleNodeIds }
            .forEach(::release)
        desired.filterNot(::isActive).forEach(::activate)
    }

    fun activateManual(key: CardKey, limit: Int, depth: Int) {
        registerCandidate(key, depth)
        val cap = limit.coerceIn(1, 4)
        if (isActive(key)) touch(key) else activate(key)
        while (order.size > cap) release(order.first())
    }

    private fun activate(key: CardKey) {
        order.add(key)
        active[key] = Any()
    }

    fun touch(key: CardKey) {
        if (order.remove(key)) order.add(key)
    }

    fun mount(key: CardKey, activation: Any, dispose: () -> Unit): Boolean {
        if (activationOf(key) !== activation) return false
        mounted.put(key, dispose)?.invoke()
        return true
    }

    fun unmount(key: CardKey, dispose: () -> Unit) {
        if (mounted[key] === dispose) mounted.remove(key)
        dispose()
    }

    private fun release(key: CardKey) {
        order.remove(key)
        active.remove(key)
        mounted.remove(key)?.invoke()
    }

    fun height(key: CardKey): Int? = heights[key]

    fun saveHeight(key: CardKey, height: Int) {
        heights[key] = height
        if (heights.size > 256) heights.remove(heights.keys.first())
    }
}

internal data class CardScrollZone(
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
    val canScrollUp: Boolean,
    val canScrollDown: Boolean,
    val canScrollLeft: Boolean = false,
    val canScrollRight: Boolean = false,
    val captureTouch: Boolean = false,
)

internal class CardScrollZones(private val zones: List<CardScrollZone> = emptyList()) {
    private fun CardScrollZone.contains(xCss: Float, yCss: Float): Boolean =
        xCss >= left && xCss < right && yCss >= top && yCss < bottom

    fun capturesTouchAt(xCss: Float, yCss: Float): Boolean =
        zones.any { it.captureTouch && it.contains(xCss, yCss) }

    fun canScrollAt(xCss: Float, yCss: Float, fingerDown: Boolean): Boolean = zones.any {
        it.contains(xCss, yCss) && if (fingerDown) it.canScrollUp else it.canScrollDown
    }

    fun canScrollHorizontalAt(xCss: Float, yCss: Float, fingerRight: Boolean): Boolean = zones.any {
        it.contains(xCss, yCss) && if (fingerRight) it.canScrollLeft else it.canScrollRight
    }

    fun hasAnyGestureAt(xCss: Float, yCss: Float): Boolean = zones.any {
        it.contains(xCss, yCss) &&
            (it.captureTouch || it.canScrollUp || it.canScrollDown || it.canScrollLeft || it.canScrollRight)
    }
}
