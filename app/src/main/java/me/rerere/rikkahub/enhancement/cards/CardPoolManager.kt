package me.rerere.rikkahub.enhancement.cards

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import kotlin.math.abs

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

internal data class VerticalBounds(val top: Float, val bottom: Float) {
    val height: Float get() = bottom - top
    val center: Float get() = (top + bottom) / 2

    fun overlapWith(other: VerticalBounds): Float =
        (minOf(bottom, other.bottom) - maxOf(top, other.top)).coerceAtLeast(0f)
}

internal enum class ScrollEdge { NONE, TOP, BOTTOM }

internal class CardPoolManager {
    private val order = LinkedHashSet<CardKey>()
    private val candidates = LinkedHashMap<CardKey, Int>()
    private val bounds = mutableMapOf<CardKey, VerticalBounds>()
    private val manualPins = LinkedHashSet<CardKey>()
    private val active = mutableStateMapOf<CardKey, Any>()
    private val mounted = mutableMapOf<CardKey, () -> Unit>()
    private val heights = LinkedHashMap<CardKey, Int>(32, 0.75f, true)
    private val _boundsVersion = MutableStateFlow(0)
    val boundsVersionFlow: StateFlow<Int> get() = _boundsVersion
    val boundsVersion: Int get() = _boundsVersion.value
    private val _reconcileVersion = MutableStateFlow(0L)
    val reconcileVersionFlow: StateFlow<Long> get() = _reconcileVersion

    fun isActive(key: CardKey): Boolean = activationOf(key) != null

    fun activationOf(key: CardKey): Any? = active[key]

    fun registerCandidate(key: CardKey, depth: Int): Boolean = candidates.put(key, depth) != depth

    fun unregisterCandidate(key: CardKey) {
        candidates.remove(key)
        clearBounds(key)
        manualPins.remove(key)
        release(key)
    }

    fun scheduleReconcile() {
        _reconcileVersion.value += 1L
    }

    fun updateBounds(key: CardKey, top: Float, bottom: Float) {
        val previous = bounds[key]
        if (previous != null && abs(previous.top - top) <= 2f && abs(previous.bottom - bottom) <= 2f) return
        bounds[key] = VerticalBounds(top, bottom)
        _boundsVersion.value += 1
    }

    fun clearBounds(key: CardKey) {
        if (bounds.remove(key) != null) _boundsVersion.value += 1
    }

    private fun isFullyVisible(card: VerticalBounds?, viewport: VerticalBounds): Boolean {
        if (card == null || card.height <= 0f) return false
        return card.overlapWith(viewport) >= minOf(card.height * 0.90f, viewport.height * 0.60f)
    }

    fun reconcileVisible(
        visibleNodeIds: Set<String>,
        limit: Int,
        viewport: VerticalBounds? = null,
        edge: ScrollEdge = ScrollEdge.NONE,
    ) {
        val ordered = candidates.entries.toList().asReversed()
        val visible = if (viewport == null || bounds.isEmpty()) {
            ordered.filter { (key, _) -> visibleNodeIds.isEmpty() || key.nodeId in visibleNodeIds }
                .sortedBy { it.value }
        } else {
            manualPins.removeAll { key -> bounds[key]?.overlapWith(viewport) == 0f }
            val hysteresis = viewport.height * 0.08f
            ordered.filter { (key, _) ->
                bounds[key]?.let { it.overlapWith(viewport) > 0f }
                    ?: (visibleNodeIds.isEmpty() || key.nodeId in visibleNodeIds)
            }.sortedWith(
                compareByDescending<Map.Entry<CardKey, Int>> { it.key in manualPins }
                    .thenByDescending { (key, _) -> isFullyVisible(bounds[key], viewport) }
                    .thenBy { (key, _) ->
                        val card = bounds[key]
                        when (edge) {
                            ScrollEdge.BOTTOM -> -(card?.bottom ?: Float.NEGATIVE_INFINITY)
                            ScrollEdge.TOP -> card?.top ?: Float.POSITIVE_INFINITY
                            ScrollEdge.NONE -> {
                                val distance = card?.let { abs(it.center - viewport.center) }
                                    ?: Float.POSITIVE_INFINITY
                                if (isActive(key) && distance.isFinite()) distance - hysteresis else distance
                            }
                        }
                    }
                    .thenByDescending { (key, _) -> bounds[key]?.overlapWith(viewport) ?: 0f }
                    .thenBy { it.value },
            )
        }
        val desired = visible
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
        manualPins.remove(key)
        manualPins.add(key)
        while (manualPins.size > cap) manualPins.remove(manualPins.first())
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
