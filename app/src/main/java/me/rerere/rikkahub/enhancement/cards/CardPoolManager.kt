package me.rerere.rikkahub.enhancement.cards

import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.security.MessageDigest
import kotlin.math.abs

internal const val DEFAULT_KEEP_ALIVE_VIEWPORT_MULTIPLIER = 1.5f
internal const val DEFAULT_KEEP_ALIVE_NODE_DISTANCE = 6
internal const val MAX_LATEST_MESSAGE_ACTIVE_CARDS = 12

internal data class CardKey(val messagePart: String, val pieceIndex: Int, val contentHash: String) {
    /** Message node id parsed from `$conversationId:$nodeId:$messageId:$partIndex` when present. */
    val nodeId: String?
        get() = messagePart.split(':').getOrNull(1)?.takeIf { it.isNotEmpty() }

    /** Message id parsed from `$conversationId:$nodeId:$messageId:$partIndex` when present. */
    val messageId: String?
        get() = messagePart.split(':').getOrNull(2)?.takeIf { it.isNotEmpty() }

    companion object {
        fun slot(messagePart: String, pieceIndex: Int): CardKey = CardKey(messagePart, pieceIndex, contentHash = "")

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

    fun gapTo(other: VerticalBounds): Float = when {
        bottom < other.top -> other.top - bottom
        top > other.bottom -> top - other.bottom
        else -> 0f
    }
}

internal enum class ScrollEdge { NONE, TOP, BOTTOM }

private data class KeepAliveCandidate(
    val key: CardKey,
    val inComposition: Boolean,
    val pixelGap: Float,
    val nodeDistance: Int,
    val recency: Int,
)

internal class CardPoolManager {
    private val order = LinkedHashSet<CardKey>()
    private val candidates = LinkedHashMap<CardKey, Int>()
    private val detached = LinkedHashSet<CardKey>()
    private val bounds = mutableMapOf<CardKey, VerticalBounds>()
    private val manualPins = LinkedHashSet<CardKey>()
    private val active = mutableStateMapOf<CardKey, Any>()
    private val sleeping = mutableStateMapOf<CardKey, Boolean>()
    private val mounted = mutableMapOf<CardKey, () -> Unit>()
    private val heights = LinkedHashMap<CardKey, Int>(32, 0.75f, true)
    private val _boundsVersion = MutableStateFlow(0)
    val boundsVersionFlow: StateFlow<Int> get() = _boundsVersion
    val boundsVersion: Int get() = _boundsVersion.value
    private val _reconcileVersion = MutableStateFlow(0L)
    val reconcileVersionFlow: StateFlow<Long> get() = _reconcileVersion
    private val _hasDetachedCards = MutableStateFlow(false)
    val hasDetachedCardsFlow: StateFlow<Boolean> get() = _hasDetachedCards

    private fun syncHasDetached() {
        _hasDetachedCards.value = detached.isNotEmpty()
    }

    fun isActive(key: CardKey): Boolean = activationOf(key) != null

    val activeCount: Int get() = order.size

    fun isSleeping(key: CardKey): Boolean = sleeping[key] == true

    fun hasPendingCandidates(): Boolean = candidates.keys.any { !isActive(it) && !isSleeping(it) }

    fun historicalActiveCount(protectedNodeId: String?): Int =
        order.count { !isProtected(it, protectedNodeId) }

    fun hasPendingProtectedCandidates(protectedNodeId: String?): Boolean =
        protectedNodeId != null && candidates.keys.any {
            isProtected(it, protectedNodeId) && !isActive(it) && !isSleeping(it)
        }

    fun isDetached(key: CardKey): Boolean = key in detached

    val hasDetachedCards: Boolean
        get() = detached.isNotEmpty()

    fun activationOf(key: CardKey): Any? = active[key]

    fun registerCandidate(key: CardKey, depth: Int): Boolean {
        val reattached = detached.remove(key)
        if (reattached) syncHasDetached()
        val depthChanged = candidates.put(key, depth) != depth
        return reattached || depthChanged
    }

    fun tryActivateImmediately(
        key: CardKey,
        limit: Int,
        depth: Int,
        scrolling: Boolean,
        protectedNodeId: String? = null,
    ): Boolean {
        registerCandidate(key, depth)
        if (isActive(key)) return true
        if (isProtected(key, protectedNodeId)) {
            val protectedActiveCount = order.count { isProtected(it, protectedNodeId) }
            if (protectedActiveCount >= MAX_LATEST_MESSAGE_ACTIVE_CARDS) return false
        } else if (scrolling || historicalActiveCount(protectedNodeId) >= limit.coerceIn(1, 4)) {
            return false
        }
        activate(key)
        return true
    }

    fun detachCandidate(key: CardKey) {
        candidates.remove(key)
        clearBounds(key)
        manualPins.remove(key)
        if (isActive(key)) {
            detached.add(key)
            syncHasDetached()
        } else {
            sleeping.remove(key)
        }
    }

    fun unregisterCandidate(key: CardKey) {
        candidates.remove(key)
        detached.remove(key)
        syncHasDetached()
        clearBounds(key)
        manualPins.remove(key)
        release(key)
    }

    fun pruneMessagePart(messagePart: String, retainedKeys: Set<CardKey>): Set<CardKey> {
        val pruned = (order + detached + candidates.keys + sleeping.keys).filterTo(mutableSetOf()) { key ->
            key.messagePart == messagePart && key !in retainedKeys
        }
        pruned.forEach(::unregisterCandidate)
        return pruned
    }

    fun pruneRemovedMessageParts(messagePrefix: String, activeMessageParts: Set<String>): Set<CardKey> {
        val prefix = "$messagePrefix:"
        val pruned = (order + detached + candidates.keys + sleeping.keys).filterTo(mutableSetOf()) { key ->
            key.messagePart.startsWith(prefix) && key.messagePart !in activeMessageParts
        }
        pruned.forEach(::unregisterCandidate)
        return pruned
    }

    fun disposeAll() {
        val keys = (order.toList() + mounted.keys.toList()).distinct()
        candidates.clear()
        sleeping.clear()
        detached.clear()
        syncHasDetached()
        bounds.clear()
        manualPins.clear()
        keys.forEach(::release)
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

    private fun isProtected(key: CardKey, protectedNodeId: String?): Boolean =
        protectedNodeId != null && key.nodeId == protectedNodeId

    private fun isKeyValidForConversation(
        key: CardKey,
        nodeIndexById: Map<String, Int>?,
        activeMessageIds: Set<String>?,
    ): Boolean {
        if (nodeIndexById != null) {
            val nodeId = key.nodeId
            if (nodeId != null && nodeId !in nodeIndexById) return false
        }
        if (activeMessageIds != null) {
            val messageId = key.messageId
            if (messageId != null && messageId !in activeMessageIds) return false
        }
        return true
    }

    private fun nodeDistanceOf(
        key: CardKey,
        nodeIndexById: Map<String, Int>?,
        minVisibleIndex: Int?,
        maxVisibleIndex: Int?,
    ): Int? {
        if (nodeIndexById == null || minVisibleIndex == null || maxVisibleIndex == null) return null
        val cardIndex = key.nodeId?.let(nodeIndexById::get) ?: return null
        return when {
            cardIndex < minVisibleIndex -> minVisibleIndex - cardIndex
            cardIndex > maxVisibleIndex -> cardIndex - maxVisibleIndex
            else -> 0
        }
    }

    fun reconcileVisible(
        visibleNodeIds: Set<String>,
        limit: Int,
        viewport: VerticalBounds? = null,
        edge: ScrollEdge = ScrollEdge.NONE,
        keepAliveMarginPx: Float? = null,
        nodeIndexById: Map<String, Int>? = null,
        activeMessageIds: Set<String>? = null,
        keepAliveNodeDistance: Int = DEFAULT_KEEP_ALIVE_NODE_DISTANCE,
        preserveActiveDuringIme: Boolean = false,
        protectedNodeId: String? = null,
    ) {
        val cap = limit.coerceIn(1, 4)
        if (viewport != null && bounds.isNotEmpty()) {
            manualPins.removeAll { key -> !isProtected(key, protectedNodeId) && bounds[key]?.overlapWith(viewport) == 0f }
        }
        val protectedDesired = if (protectedNodeId == null) {
            emptyList()
        } else {
            (candidates.keys union order)
                .filter { key ->
                    isProtected(key, protectedNodeId) && isKeyValidForConversation(key, nodeIndexById, activeMessageIds)
                }
                .sortedWith(
                    compareByDescending<CardKey> { it in candidates }
                        .thenByDescending { it in manualPins }
                        .thenByDescending { key ->
                            val card = bounds[key]
                            if (viewport != null && card != null) card.overlapWith(viewport) > 0f
                            else visibleNodeIds.isEmpty() || key.nodeId in visibleNodeIds
                        }
                        .thenBy { it.pieceIndex },
                )
                .take(MAX_LATEST_MESSAGE_ACTIVE_CARDS)
        }
        val ordered = candidates.entries.filterNot { isProtected(it.key, protectedNodeId) }.asReversed()
        val visible = if (viewport == null || bounds.isEmpty()) {
            ordered.filter { (key, _) -> visibleNodeIds.isEmpty() || key.nodeId in visibleNodeIds }
                .sortedBy { it.value }
        } else {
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
        val historicalDesired = visible
            .take(cap)
            .mapTo(LinkedHashSet()) { it.key }

        val remainingSlots = cap - historicalDesired.size
        if (remainingSlots > 0 && order.isNotEmpty()) {
            val effectiveMargin = (
                keepAliveMarginPx ?: ((viewport?.height ?: 0f) * DEFAULT_KEEP_ALIVE_VIEWPORT_MULTIPLIER)
                ).coerceAtLeast(0f)
            val keepAliveBounds = viewport?.let {
                VerticalBounds(it.top - effectiveMargin, it.bottom + effectiveMargin)
            }
            val visibleIndices = if (nodeIndexById != null) {
                visibleNodeIds.mapNotNull(nodeIndexById::get)
            } else {
                emptyList()
            }
            val minVisibleIndex = visibleIndices.minOrNull()
            val maxVisibleIndex = visibleIndices.maxOrNull()
            val recency = order.withIndex().associate { (idx, key) -> key to idx }

            order
                .asSequence()
                .filter { key -> !isProtected(key, protectedNodeId) && key !in historicalDesired }
                .mapNotNull { key ->
                    if (!isKeyValidForConversation(key, nodeIndexById, activeMessageIds)) return@mapNotNull null

                    val inComposition = key in candidates
                    val isDetachedCard = key in detached
                    if (!inComposition && !isDetachedCard) return@mapNotNull null

                    val cardBounds = bounds[key]
                    val nodeDistance = nodeDistanceOf(key, nodeIndexById, minVisibleIndex, maxVisibleIndex)

                    val eligible = when {
                        preserveActiveDuringIme -> true
                        inComposition && keepAliveBounds != null && cardBounds != null ->
                            cardBounds.overlapWith(keepAliveBounds) > 0f
                        nodeDistance != null -> nodeDistance <= keepAliveNodeDistance
                        inComposition && visibleNodeIds.isEmpty() -> true
                        isDetachedCard && nodeIndexById != null && visibleIndices.isEmpty() -> true
                        isDetachedCard && visibleNodeIds.isNotEmpty() && key.nodeId in visibleNodeIds -> true
                        else -> false
                    }
                    if (!eligible) return@mapNotNull null

                    val pixelGap = if (inComposition && viewport != null && cardBounds != null) {
                        cardBounds.gapTo(viewport)
                    } else {
                        Float.POSITIVE_INFINITY
                    }
                    KeepAliveCandidate(
                        key = key,
                        inComposition = inComposition,
                        pixelGap = pixelGap,
                        nodeDistance = nodeDistance ?: Int.MAX_VALUE,
                        recency = recency[key] ?: -1,
                    )
                }
                .sortedWith(
                    compareByDescending<KeepAliveCandidate> { it.inComposition }
                        .thenBy { it.pixelGap }
                        .thenBy { it.nodeDistance }
                        .thenByDescending { it.recency },
                )
                .take(remainingSlots)
                .forEach { historicalDesired.add(it.key) }
        }

        val desired = LinkedHashSet<CardKey>(protectedDesired.size + historicalDesired.size).apply {
            addAll(protectedDesired)
            addAll(historicalDesired)
        }
        order.filter { it !in desired }
            .sortedBy { it.nodeId in visibleNodeIds }
            .forEach(::release)
        desired.filterNot(::isActive).forEach(::activate)
        candidates.keys.forEach { key ->
            if (key in desired) sleeping.remove(key) else sleeping[key] = true
        }
    }

    fun activateManual(key: CardKey, limit: Int, depth: Int, protectedNodeId: String? = null) {
        registerCandidate(key, depth)
        val cap = limit.coerceIn(1, 4)
        val protected = isProtected(key, protectedNodeId)
        manualPins.remove(key)
        manualPins.add(key)
        val pinCap = if (protected) MAX_LATEST_MESSAGE_ACTIVE_CARDS else cap
        val samePoolPins = manualPins.filter { isProtected(it, protectedNodeId) == protected }
        manualPins.removeAll(samePoolPins.dropLast(pinCap).toSet())
        if (isActive(key)) touch(key) else activate(key)
        if (protected) {
            while (order.count { isProtected(it, protectedNodeId) } > MAX_LATEST_MESSAGE_ACTIVE_CARDS) {
                release(order.first { it != key && isProtected(it, protectedNodeId) })
            }
        } else {
            while (historicalActiveCount(protectedNodeId) > cap) {
                val victim = order.firstOrNull { it in detached && !isProtected(it, protectedNodeId) }
                    ?: order.first { it != key && !isProtected(it, protectedNodeId) }
                release(victim)
            }
        }
    }

    private fun activate(key: CardKey) {
        sleeping.remove(key)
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
        detached.remove(key)
        syncHasDetached()
        active.remove(key)
        if (key in candidates) sleeping[key] = true else sleeping.remove(key)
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

internal fun isRetainedCardReusable(
    storedWebKey: CardWebViewKey,
    storedActivation: Any,
    storedReloadEpoch: Int,
    webKey: CardWebViewKey,
    activation: Any?,
    reloadEpoch: Int,
    isDestroyed: Boolean,
): Boolean = activation != null &&
    !isDestroyed &&
    storedWebKey == webKey &&
    storedActivation === activation &&
    storedReloadEpoch == reloadEpoch
