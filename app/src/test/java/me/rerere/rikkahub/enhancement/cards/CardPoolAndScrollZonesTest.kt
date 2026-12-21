package me.rerere.rikkahub.enhancement.cards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardPoolAndScrollZonesTest {
    @Test
    fun scrollingWithinOneMessageWakesCardsInTheViewport() {
        val pool = CardPoolManager()
        val cards = List(5) { CardKey.of("conv:node:msg:0", it, "<div>Card $it</div>") }
        cards.forEachIndexed { index, card ->
            pool.registerCandidate(card, depth = 0)
            pool.updateBounds(card, index * 100f, (index + 1) * 100f)
        }

        pool.reconcileVisible(setOf("node"), 2, VerticalBounds(0f, 180f))
        assertEquals(cards.slice(0..1), cards.filter(pool::isActive))
        pool.reconcileVisible(setOf("node"), 2, VerticalBounds(100f, 280f))
        assertEquals(cards.slice(1..2), cards.filter(pool::isActive))
        pool.reconcileVisible(setOf("node"), 2, VerticalBounds(300f, 480f))
        assertEquals(cards.slice(3..4), cards.filter(pool::isActive))
    }

    @Test
    fun centeredOlderCardReplacesAnActiveNewerCardThatBarelyPeeksIntoView() {
        val pool = CardPoolManager()
        val older = CardKey.of("conv:older:msg:0", 0, "<div>Older</div>")
        val newer = CardKey.of("conv:newer:msg:0", 0, "<div>Newer</div>")
        pool.registerCandidate(older, depth = 1)
        pool.registerCandidate(newer, depth = 0)
        pool.updateBounds(older, 20f, 80f)
        pool.updateBounds(newer, 90f, 150f)
        val nodes = setOf("older", "newer")

        pool.reconcileVisible(nodes, 1, VerticalBounds(90f, 190f))
        assertTrue(pool.isActive(newer))
        pool.reconcileVisible(nodes, 1, VerticalBounds(0f, 100f))
        assertTrue(pool.isActive(older))
        assertFalse(pool.isActive(newer))
    }

    @Test
    fun manuallyWokenCardStaysPinnedUntilItLeavesTheViewport() {
        val pool = CardPoolManager()
        val centered = CardKey.of("conv:node:msg:0", 0, "<div>Centered</div>")
        val pinned = CardKey.of("conv:node:msg:0", 1, "<div>Pinned</div>")
        pool.registerCandidate(centered, depth = 0)
        pool.registerCandidate(pinned, depth = 0)
        pool.updateBounds(centered, 20f, 80f)
        pool.updateBounds(pinned, 90f, 150f)
        val nodes = setOf("node")

        pool.reconcileVisible(nodes, 1, VerticalBounds(0f, 100f))
        assertTrue(pool.isActive(centered))
        pool.activateManual(pinned, limit = 1, depth = 0)
        pool.reconcileVisible(nodes, 1, VerticalBounds(-1f, 99f))
        assertTrue(pool.isActive(pinned))
        pool.reconcileVisible(nodes, 1, VerticalBounds(-10f, 90f))
        assertFalse(pool.isActive(pinned))
        assertTrue(pool.isActive(centered))
        pool.reconcileVisible(nodes, 1, VerticalBounds(0f, 100f))
        assertFalse(pool.isActive(pinned))
    }

    @Test
    fun touchingACardChangesEvictionOrderAndKeepsItsCachedHeight() {
        val pool = CardPoolManager()
        val first = CardKey.of("thread:node:branch1:0", 0, "<div>same</div>")
        val second = CardKey.of("thread:node:branch2:0", 0, "<div>same</div>")
        val third = CardKey.of("thread:other:branch1:0", 0, "<div>other</div>")
        pool.activateManual(first, 2, 0)
        pool.activateManual(second, 2, 0)
        pool.saveHeight(second, 200)
        pool.touch(first)
        pool.activateManual(third, 2, 0)
        assertTrue(pool.isActive(first))
        assertFalse(pool.isActive(second))
        assertTrue(pool.isActive(third))
        assertEquals(200, pool.height(second))
        assertNull(pool.height(first))
        assertNull(pool.height(second.copy(pieceIndex = 1)))
        assertNull(pool.height(CardKey.of(second.messagePart, 0, "<div>new</div>")))
    }

    @Test
    fun disposesEvictedAndReleasedMountsImmediatelyAndKeepsHeights() {
        val pool = CardPoolManager()
        val first = CardKey.of("first", 0, "<div>A</div>")
        val second = CardKey.of("second", 0, "<div>B</div>")
        val disposed = mutableListOf<CardKey>()
        pool.activateManual(first, 1, 0)
        pool.saveHeight(first, 180)
        val firstActivation = checkNotNull(pool.activationOf(first))
        assertTrue(pool.mount(first, firstActivation) { disposed += first })

        pool.activateManual(second, 1, 0)
        assertEquals(listOf(first), disposed)
        assertFalse(pool.mount(first, firstActivation) { error("Inactive card mounted") })
        assertEquals(180, pool.height(first))

        assertTrue(pool.mount(second, checkNotNull(pool.activationOf(second))) { disposed += second })
        pool.unregisterCandidate(second)
        assertEquals(listOf(first, second), disposed)

        pool.activateManual(first, 1, 0)
        assertFalse(pool.mount(first, firstActivation) { error("Stale activation mounted") })
        assertTrue(pool.mount(first, checkNotNull(pool.activationOf(first))) { disposed += first })
        assertEquals(180, pool.height(first))
    }

    @Test
    fun scrollRequiresHitAndRoomInGestureDirection() {
        val zones = CardScrollZones(
            listOf(
                CardScrollZone(0f, 10f, 50f, 80f, false, true, canScrollLeft = true, canScrollRight = false),
                CardScrollZone(100f, 10f, 200f, 40f, false, false, captureTouch = true),
            ),
        )
        assertTrue(zones.canScrollAt(10f, 20f, fingerDown = false))
        assertFalse(zones.canScrollAt(10f, 20f, fingerDown = true))
        assertTrue(zones.canScrollHorizontalAt(10f, 20f, fingerRight = true))
        assertFalse(zones.canScrollHorizontalAt(10f, 20f, fingerRight = false))
        assertTrue(zones.capturesTouchAt(150f, 25f))
        assertFalse(zones.capturesTouchAt(10f, 20f))
        assertFalse(zones.canScrollAt(10f, 80f, fingerDown = false))
        assertFalse(zones.canScrollAt(50f, 20f, fingerDown = false))
    }

    @Test
    fun captureHeightRejectsOversizedOrInvalidZones() {
        assertTrue(isCardTouchCaptureHeightAllowed(10f, 11f))
        assertTrue(isCardTouchCaptureHeightAllowed(10f, 106f))
        for (bottom in listOf(9f, 10.5f, 106.5f, 800f, Float.POSITIVE_INFINITY, Float.NaN)) {
            assertFalse(isCardTouchCaptureHeightAllowed(10f, bottom))
        }
    }

    @Test
    fun autoActivationPrefersNewerDepthWhileManualWakeStillOverrides() {
        val pool = CardPoolManager()
        val newestA = CardKey.of("msg3", 0, "<div>A</div>")
        val newestB = CardKey.of("msg3", 1, "<div>B</div>")
        val older = CardKey.of("msg2", 0, "<div>Old</div>")

        pool.registerCandidate(newestA, depth = 0)
        pool.registerCandidate(newestB, depth = 0)
        pool.registerCandidate(older, depth = 1)
        pool.reconcileVisible(emptySet(), limit = 2)

        assertTrue(pool.isActive(newestA))
        assertTrue(pool.isActive(newestB))
        assertFalse(pool.isActive(older))

        pool.touch(newestB)
        pool.activateManual(older, limit = 2, depth = 1)
        assertTrue(pool.isActive(older))
        assertFalse(pool.isActive(newestA))
        assertTrue(pool.isActive(newestB))

        pool.reconcileVisible(emptySet(), limit = 2)
        assertFalse(pool.isActive(older))
        assertTrue(pool.isActive(newestA))
        assertTrue(pool.isActive(newestB))
    }

    @Test
    fun unregisteringActiveCardLetsWaitingVisibleCardWake() {
        val pool = CardPoolManager()
        val first = CardKey.of("conv:node2:m2:0", 0, "<div>First</div>")
        val waiting = CardKey.of("conv:node1:m1:0", 0, "<div>Waiting</div>")
        val visible = setOf("node2", "node1")
        pool.registerCandidate(first, depth = 0)
        pool.registerCandidate(waiting, depth = 1)
        pool.reconcileVisible(visible, limit = 1)
        assertTrue(pool.isActive(first))
        assertFalse(pool.isActive(waiting))

        pool.unregisterCandidate(first)
        pool.reconcileVisible(visible, limit = 1)
        assertFalse(pool.isActive(first))
        assertTrue(pool.isActive(waiting))
    }

    @Test
    fun scrollSettledVisibleHistoricalCardAutoWakesAndHibernatesOffscreenCard() {
        val pool = CardPoolManager()
        val bottomA = CardKey.of("conv:node4:m4:0", 0, "<div>A</div>")
        val scrolledBack = CardKey.of("conv:node1:m1:0", 0, "<div>OldVisible</div>")

        pool.registerCandidate(bottomA, depth = 0)
        pool.registerCandidate(scrolledBack, depth = 3)
        pool.reconcileVisible(setOf("node4", "node1"), limit = 1)
        assertTrue(pool.isActive(bottomA))
        assertFalse(pool.isActive(scrolledBack))

        pool.reconcileVisible(setOf("node1"), limit = 1)
        assertTrue(pool.isActive(scrolledBack))
        assertFalse(pool.isActive(bottomA))

        pool.activateManual(bottomA, limit = 1, depth = 0)
        assertTrue(pool.isActive(bottomA))
        assertFalse(pool.isActive(scrolledBack))
        pool.reconcileVisible(setOf("node1"), limit = 1)
        assertFalse(pool.isActive(bottomA))
        assertTrue(pool.isActive(scrolledBack))
    }
}
