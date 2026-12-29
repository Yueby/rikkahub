package me.rerere.rikkahub.enhancement.cards

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CardPoolAndScrollZonesTest {
    @Test
    fun candidatesSleepOnlyAfterReconciliationOrEviction() {
        val pool = CardPoolManager()
        val first = CardKey("chat:first:m1:0", 0, "")
        val second = CardKey("chat:second:m2:0", 0, "")
        pool.registerCandidate(first, depth = 0)
        pool.registerCandidate(second, depth = 1)
        assertTrue(pool.hasPendingCandidates())
        assertFalse(pool.isSleeping(first))
        assertFalse(pool.isSleeping(second))

        pool.reconcileVisible(emptySet(), limit = 1)
        assertTrue(pool.isActive(first))
        assertFalse(pool.isSleeping(first))
        assertTrue(pool.isSleeping(second))
        assertFalse(pool.hasPendingCandidates())

        pool.activateManual(second, limit = 1, depth = 1)
        assertTrue(pool.isActive(second))
        assertFalse(pool.isSleeping(second))
        assertTrue(pool.isSleeping(first))

        pool.detachCandidate(first)
        assertFalse(pool.isSleeping(first))
        assertFalse(pool.hasPendingCandidates())
        pool.registerCandidate(first, depth = 0)
        assertTrue(pool.hasPendingCandidates())
        pool.reconcileVisible(setOf("second"), limit = 1)
        assertTrue(pool.isSleeping(first))
        pool.unregisterCandidate(first)
        assertFalse(pool.isSleeping(first))

        pool.registerCandidate(first, depth = 0)
        pool.reconcileVisible(setOf("second"), limit = 1)
        assertTrue(pool.isSleeping(first))
        pool.disposeAll()
        assertFalse(pool.isSleeping(first))
        assertEquals(0, pool.activeCount)
    }

    @Test
    fun immediateActivationRequiresIdleScrollAndAnAvailableSlot() {
        val pool = CardPoolManager()
        val first = CardKey("chat:first:m1:0", 0, "")
        val second = CardKey("chat:second:m2:0", 0, "")
        assertFalse(pool.tryActivateImmediately(first, limit = 0, depth = 0, scrolling = true))
        assertTrue(pool.hasPendingCandidates())
        assertEquals(0, pool.activeCount)

        assertTrue(pool.tryActivateImmediately(first, limit = 0, depth = 0, scrolling = false))
        val activation = pool.activationOf(first)
        assertTrue(pool.tryActivateImmediately(first, limit = 0, depth = 0, scrolling = true))
        assertEquals(activation, pool.activationOf(first))
        assertFalse(pool.tryActivateImmediately(second, limit = 0, depth = 1, scrolling = false))
        assertTrue(pool.hasPendingCandidates())
        assertFalse(pool.isSleeping(second))
        assertEquals(1, pool.activeCount)
    }

    @Test
    fun allFiveLatestReplyCardsActivateImmediatelyAndThroughReconciliation() {
        val pool = CardPoolManager()
        val latest = List(5) { CardKey("chat:latest:m2:0", it, "") }

        latest.forEach { card ->
            assertTrue(
                pool.tryActivateImmediately(card, limit = 2, depth = 0, scrolling = true, protectedNodeId = "latest")
            )
        }
        assertTrue(latest.all { pool.isActive(it) && !pool.isSleeping(it) })

        pool.disposeAll()
        latest.forEach { pool.registerCandidate(it, depth = 0) }
        assertTrue(pool.hasPendingProtectedCandidates("latest"))
        pool.reconcileVisible(setOf("old"), limit = 2, protectedNodeId = "latest")
        assertTrue(latest.all { pool.isActive(it) && !pool.isSleeping(it) })
        assertFalse(pool.hasPendingProtectedCandidates("latest"))
    }

    @Test
    fun scrollingWakesOnlyTwoHistoricalCardsAlongsideFiveLatestReplyCards() {
        val pool = CardPoolManager()
        val latest = List(5) { CardKey("chat:latest:m2:0", it, "") }
        val older = List(3) { CardKey("chat:old:m1:0", it, "") }
        val viewport = VerticalBounds(0f, 1000f)
        latest.forEach { pool.registerCandidate(it, depth = 0) }
        older.forEach { pool.registerCandidate(it, depth = 1) }
        pool.reconcileVisible(setOf("latest"), limit = 2, viewport = viewport, protectedNodeId = "latest")
        assertTrue(older.all(pool::isSleeping))

        pool.updateBounds(older[0], 100f, 300f)
        pool.updateBounds(older[1], 400f, 600f)
        pool.updateBounds(older[2], 700f, 900f)
        pool.reconcileVisible(
            setOf("old"),
            limit = 2,
            viewport = viewport,
            edge = ScrollEdge.TOP,
            protectedNodeId = "latest"
        )

        assertTrue(older.take(2).all(pool::isActive))
        assertTrue(pool.isSleeping(older.last()))
        assertEquals(2, pool.historicalActiveCount("latest"))
        assertTrue(latest.all { pool.isActive(it) && !pool.isSleeping(it) })
    }

    @Test
    fun detachedLatestReplyStaysActiveAlongsideNearbyOlderCard() {
        val pool = CardPoolManager()
        val older = CardKey("chat:old:m1:0", 0, "")
        val latest = CardKey("chat:latest:m2:0", 0, "")
        pool.tryActivateImmediately(latest, limit = 2, depth = 0, scrolling = false)
        pool.tryActivateImmediately(older, limit = 2, depth = 9, scrolling = false)
        val activation = checkNotNull(pool.activationOf(latest))
        pool.updateBounds(older, 1100f, 1300f)
        pool.updateBounds(latest, 4000f, 4200f)

        fun reconcile() {
            pool.reconcileVisible(
                visibleNodeIds = setOf("visible"),
                limit = 1,
                viewport = VerticalBounds(0f, 1000f),
                nodeIndexById = mapOf("visible" to 0, "old" to 1, "latest" to 10),
                activeMessageIds = setOf("m1", "m2"),
                protectedNodeId = "latest",
            )
            assertEquals(activation, pool.activationOf(latest))
            assertTrue(pool.isActive(older))
        }

        reconcile()
        pool.detachCandidate(latest)
        reconcile()
        assertTrue(pool.isDetached(latest))
    }

    @Test
    fun manualHistoricalWakeEvictsDetachedHistoricalCardBeforeLatestReplyCards() {
        val pool = CardPoolManager()
        val latest = List(5) { CardKey("chat:latest:m2:0", it, "") }
        val older = CardKey("chat:old:m1:0", 0, "")
        val visible = List(2) { CardKey("chat:visible:m3:0", it, "") }
        val initial = latest + older + visible.first()
        initial.forEach {
            assertTrue(
                pool.tryActivateImmediately(it, limit = 2, depth = 0, scrolling = false, protectedNodeId = "latest")
            )
        }
        latest.forEach(pool::detachCandidate)
        pool.detachCandidate(older)
        assertFalse(
            pool.tryActivateImmediately(
                visible.last(),
                limit = 2,
                depth = 0,
                scrolling = false,
                protectedNodeId = "latest"
            ),
        )

        pool.activateManual(visible.last(), limit = 2, depth = 0, protectedNodeId = "latest")
        assertTrue(latest.all { pool.isActive(it) && !pool.isSleeping(it) })
        assertFalse(pool.isActive(older))
        assertTrue(visible.all(pool::isActive))
        assertEquals(2, pool.historicalActiveCount("latest"))
    }

    @Test
    fun previousLatestReplyEntersHistoricalPoolWhenNewReplyArrives() {
        val pool = CardPoolManager()
        val firstReply = List(5) { CardKey("chat:node1:m1:0", it, "") }
        val newReply = CardKey("chat:node2:m2:0", 0, "")
        val disposed = mutableListOf<CardKey>()
        firstReply.forEachIndexed { index, card ->
            pool.registerCandidate(card, depth = 0)
            val top = index * 400f
            pool.updateBounds(card, top, top + 200f)
        }
        val viewport = VerticalBounds(0f, 600f)
        pool.reconcileVisible(setOf("node1"), limit = 2, viewport = viewport, protectedNodeId = "node1")
        firstReply.forEach { card ->
            assertTrue(pool.mount(card, checkNotNull(pool.activationOf(card))) { disposed += card })
        }
        pool.registerCandidate(newReply, depth = 0)

        pool.reconcileVisible(setOf("node1"), limit = 2, viewport = viewport, protectedNodeId = "node2")

        assertTrue(pool.isActive(newReply))
        assertTrue(firstReply.take(2).all(pool::isActive))
        assertTrue(firstReply.drop(2).all { !pool.isActive(it) && pool.isSleeping(it) })
        assertEquals(firstReply.drop(2), disposed)
    }

    @Test
    fun latestReplySafetyCeilingAppliesToAutomaticAndManualActivation() {
        val pool = CardPoolManager()
        val latest = List(MAX_LATEST_MESSAGE_ACTIVE_CARDS + 1) { CardKey("chat:latest:m2:0", it, "") }
        val historical = CardKey("chat:old:m1:0", 0, "")
        assertTrue(pool.tryActivateImmediately(historical, limit = 1, depth = 1, scrolling = false))
        latest.forEachIndexed { index, card ->
            assertEquals(
                index < MAX_LATEST_MESSAGE_ACTIVE_CARDS,
                pool.tryActivateImmediately(card, limit = 1, depth = 0, scrolling = true, protectedNodeId = "latest"),
            )
        }
        pool.reconcileVisible(setOf("old"), limit = 1, protectedNodeId = "latest")
        assertTrue(latest.dropLast(1).all(pool::isActive))
        assertTrue(pool.isSleeping(latest.last()))

        pool.activateManual(latest.last(), limit = 1, depth = 0, protectedNodeId = "latest")
        assertTrue(pool.isSleeping(latest.first()))
        assertTrue(latest.drop(1).all(pool::isActive))
        assertTrue(pool.isActive(historical))

        // A historical wake must preserve the protected pin, even if viewport bounds shift.
        val newlyWokenHistorical = CardKey("chat:old:m1:1", 0, "")
        pool.updateBounds(latest.last(), 100f, 200f)
        pool.updateBounds(newlyWokenHistorical, 0f, 100f)
        pool.activateManual(newlyWokenHistorical, limit = 1, depth = 1, protectedNodeId = "latest")
        pool.reconcileVisible(
            setOf("latest", "old"),
            limit = 1,
            viewport = VerticalBounds(0f, 100f),
            protectedNodeId = "latest"
        )

        assertTrue(pool.isActive(latest.last()))
        assertEquals(MAX_LATEST_MESSAGE_ACTIVE_CARDS + 1, pool.activeCount)
        assertTrue(pool.isActive(newlyWokenHistorical))
    }

    @Test
    fun pruningMessagePartReleasesMissingCardsAndPreservesOtherSlots() {
        val pool = CardPoolManager()
        val messagePart = "chat:latest:m2:0"
        val retained = CardKey.slot(messagePart, 0)
        val attached = CardKey.slot(messagePart, 1)
        val detached = CardKey.slot(messagePart, 2)
        val sleeping = CardKey.slot(messagePart, MAX_LATEST_MESSAGE_ACTIVE_CARDS)
        val pending = CardKey.slot(messagePart, MAX_LATEST_MESSAGE_ACTIVE_CARDS + 1)
        val otherPart = CardKey.slot("chat:latest:m2:1", 0)
        val mounted = listOf(retained, attached, detached, otherPart)
        val filler = List(MAX_LATEST_MESSAGE_ACTIVE_CARDS - mounted.size) { CardKey.slot(messagePart, it + 3) }
        val disposed = mutableSetOf<CardKey>()
        (mounted + filler).forEach { card ->
            assertTrue(pool.tryActivateImmediately(card, 1, 0, scrolling = true, protectedNodeId = "latest"))
            assertTrue(pool.mount(card, checkNotNull(pool.activationOf(card))) { disposed += card })
        }
        pool.registerCandidate(sleeping, depth = 0)
        pool.reconcileVisible(setOf("latest"), limit = 1, protectedNodeId = "latest")
        assertTrue(pool.isSleeping(sleeping))
        pool.detachCandidate(detached)
        assertTrue(pool.isDetached(detached))
        pool.registerCandidate(pending, depth = 0)
        val kept = setOf(retained) + filler
        val expectedPruned = setOf(attached, detached, sleeping, pending)

        assertEquals(expectedPruned, pool.pruneMessagePart(messagePart, kept))
        assertTrue(expectedPruned.none(pool::isActive))
        assertTrue(expectedPruned.none(pool::isSleeping))
        assertFalse(pool.hasDetachedCards)
        assertTrue(pool.isActive(otherPart))
        assertEquals(setOf(attached, detached), disposed)
        assertEquals(emptySet<CardKey>(), pool.pruneMessagePart(messagePart, kept))

        pool.reconcileVisible(setOf("latest"), limit = 1, protectedNodeId = "latest")
        assertTrue(expectedPruned.none(pool::isActive))
        assertTrue(kept.all(pool::isActive))
        assertTrue(pool.isActive(otherPart))
    }

    @Test
    fun detachedLatestReplyIsReleasedWhenItsBranchChangesOrItsNodeIsDeleted() {
        val latest = CardKey("chat:latest:m2:0", 0, "")
        val branchSwitched = mapOf("visible" to 0, "latest" to 1) to setOf("m1", "m2b")
        val nodeDeleted = mapOf("visible" to 0) to setOf("m1", "m2")

        for ((nodeIndex, activeMessages) in listOf(branchSwitched, nodeDeleted)) {
            val pool = CardPoolManager()
            var disposed = false
            assertTrue(pool.tryActivateImmediately(latest, limit = 3, depth = 0, scrolling = false))
            assertTrue(pool.mount(latest, checkNotNull(pool.activationOf(latest))) { disposed = true })
            pool.detachCandidate(latest)

            pool.reconcileVisible(
                visibleNodeIds = setOf("visible"),
                limit = 3,
                nodeIndexById = nodeIndex,
                activeMessageIds = activeMessages,
                protectedNodeId = "latest",
            )

            assertTrue(disposed)
            assertFalse(pool.isActive(latest))
            assertFalse(pool.hasDetachedCards)
            assertFalse(pool.isSleeping(latest))
        }
    }

    @Test
    fun materialBoundsChangesInvalidateSettledVisibility() {
        val pool = CardPoolManager()
        val key = CardKey("chat:node:message", 0, "")
        pool.updateBounds(key, 0f, 50f)
        val initial = pool.boundsVersion
        pool.updateBounds(key, 1f, 52f)
        assertEquals(initial, pool.boundsVersion)
        pool.updateBounds(key, 0f, 75f)
        assertEquals(initial + 1, pool.boundsVersion)
        pool.clearBounds(key)
        assertEquals(initial + 2, pool.boundsVersion)
    }

    @Test
    fun grantsOneShortLivedAuthorizationOnlyForCompletedClicks() {
        val click = CardClickAuthorization(touchSlopPx = 8f)
        click.down(10f, 10f)
        assertFalse(click.consume(100, 3_000))
        click.up(11f, 12f, 110)
        assertTrue(click.consume(120, 3_000))
        assertFalse(click.consume(121, 3_000))

        click.down(10f, 10f)
        click.move(19f, 10f)
        click.up(10f, 10f, 200)
        assertFalse(click.consume(210, 3_000))

        click.down(10f, 10f)
        click.up(10f, 19f, 210)
        assertFalse(click.consume(220, 3_000))
        click.down(10f, 10f)
        click.cancel()
        click.up(10f, 10f, 220)
        assertFalse(click.consume(230, 3_000))

        click.down(10f, 10f)
        click.up(10f, 10f, 300)
        assertFalse(click.consume(3_301, 3_000))
    }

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
    fun scrollingToBottomWakesFullyVisibleBottomCardOverPartiallyClippedActiveCard() {
        val pool = CardPoolManager()
        val card4 = CardKey.of("conv:n4:m4:0", 0, "<div>Card 4</div>")
        val card5 = CardKey.of("conv:n5:m5:0", 0, "<div>Card 5</div>")
        val card6 = CardKey.of("conv:n6:m6:0", 0, "<div>Card 6</div>")
        pool.registerCandidate(card4, depth = 2)
        pool.registerCandidate(card5, depth = 1)
        pool.registerCandidate(card6, depth = 0)
        val viewport = VerticalBounds(300f, 1950f)
        val nodes = setOf("n4", "n5", "n6")

        // Previously scrolled past Card 4 and Card 5, so both became active.
        pool.updateBounds(card4, 400f, 900f)
        pool.updateBounds(card5, 960f, 1460f)
        pool.updateBounds(card6, 1600f, 2100f)
        pool.reconcileVisible(nodes, 2, viewport, ScrollEdge.NONE)
        assertEquals(listOf(card4, card5), listOf(card4, card5, card6).filter(pool::isActive))

        // Scroll down to bottom: Card 4 is now clipped behind top bar (~55% visible), while Card 5 & Card 6 are 100% visible.
        pool.updateBounds(card4, 150f, 580f)
        pool.updateBounds(card5, 660f, 1200f)
        pool.updateBounds(card6, 1380f, 1750f)
        pool.reconcileVisible(nodes, 2, viewport, ScrollEdge.BOTTOM)
        assertEquals(listOf(card5, card6), listOf(card4, card5, card6).filter(pool::isActive))
    }

    @Test
    fun scrollEdgePrefersBottomOrTopCardsWhenThreeShortCardsAllFit() {
        val pool = CardPoolManager()
        val topCard = CardKey.of("conv:n1:m1:0", 0, "<div>Top</div>")
        val midCard = CardKey.of("conv:n2:m2:0", 0, "<div>Mid</div>")
        val botCard = CardKey.of("conv:n3:m3:0", 0, "<div>Bot</div>")
        pool.registerCandidate(topCard, depth = 2)
        pool.registerCandidate(midCard, depth = 1)
        pool.registerCandidate(botCard, depth = 0)
        pool.updateBounds(topCard, 350f, 650f)
        pool.updateBounds(midCard, 700f, 1000f)
        pool.updateBounds(botCard, 1050f, 1350f)
        val viewport = VerticalBounds(300f, 1950f)
        val nodes = setOf("n1", "n2", "n3")

        pool.reconcileVisible(nodes, 2, viewport, ScrollEdge.BOTTOM)
        assertEquals(listOf(midCard, botCard), listOf(topCard, midCard, botCard).filter(pool::isActive))

        pool.reconcileVisible(nodes, 2, viewport, ScrollEdge.TOP)
        assertEquals(listOf(topCard, midCard), listOf(topCard, midCard, botCard).filter(pool::isActive))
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

    @Test
    fun touchDeciderLocksCardOwnershipWhenReachingEdgeMidDrag() {
        val decider = CardTouchGestureDecider(touchSlopPx = 24f)
        val zones = CardScrollZones()
        var canScrollDown = true

        assertTrue(decider.onDown(20f, 20f, 100f, 500f, heightCapped = true, zones = zones))
        assertEquals(CardTouchOwnership.UNDECIDED, decider.ownership)

        // Small jitter below decision slop keeps ownership undecided and disallows parent intercept.
        assertTrue(
            decider.onMove(
                20f,
                18f,
                100f,
                495f,
                heightCapped = true,
                zones = zones,
                canScrollHorizontally = { false },
                canScrollVertically = { dir -> dir > 0 && canScrollDown },
            ),
        )
        assertEquals(CardTouchOwnership.UNDECIDED, decider.ownership)

        // Crossing decision slop while card can scroll locks gesture to CARD.
        assertTrue(
            decider.onMove(
                20f,
                10f,
                100f,
                485f,
                heightCapped = true,
                zones = zones,
                canScrollHorizontally = { false },
                canScrollVertically = { dir -> dir > 0 && canScrollDown },
            ),
        )
        assertEquals(CardTouchOwnership.CARD, decider.ownership)

        // Reaching bottom edge mid-gesture MUST stay locked to CARD so parent LazyColumn does not jump.
        canScrollDown = false
        assertTrue(
            decider.onMove(
                20f,
                0f,
                100f,
                200f,
                heightCapped = true,
                zones = zones,
                canScrollHorizontally = { false },
                canScrollVertically = { dir -> dir > 0 && canScrollDown },
            ),
        )
        assertEquals(CardTouchOwnership.CARD, decider.ownership)

        // Lifting finger and starting a new drag at the bottom edge hands off to PARENT immediately.
        decider.reset()
        assertTrue(decider.onDown(20f, 20f, 100f, 500f, heightCapped = true, zones = zones))
        assertFalse(
            decider.onMove(
                20f,
                10f,
                100f,
                485f,
                heightCapped = true,
                zones = zones,
                canScrollHorizontally = { false },
                canScrollVertically = { dir -> dir > 0 && canScrollDown },
            ),
        )
        assertEquals(CardTouchOwnership.PARENT, decider.ownership)
    }

    @Test
    fun touchDeciderSeparatesHorizontalZoneScrollFromParentVerticalScroll() {
        val decider = CardTouchGestureDecider(touchSlopPx = 24f)
        val tabBar = CardScrollZones(
            listOf(CardScrollZone(0f, 0f, 300f, 48f, false, false, canScrollLeft = false, canScrollRight = true)),
        )

        // Vertical drag over a horizontally-scrollable tab bar hands off to PARENT.
        assertTrue(decider.onDown(50f, 20f, 150f, 300f, heightCapped = false, zones = tabBar))
        assertFalse(
            decider.onMove(
                50f,
                35f,
                150f,
                320f,
                heightCapped = false,
                zones = tabBar,
                canScrollHorizontally = { false },
                canScrollVertically = { false },
            ),
        )
        assertEquals(CardTouchOwnership.PARENT, decider.ownership)

        // Horizontal drag left over the same tab bar locks to CARD.
        decider.reset()
        assertTrue(decider.onDown(50f, 20f, 150f, 300f, heightCapped = false, zones = tabBar))
        assertTrue(
            decider.onMove(
                35f,
                20f,
                130f,
                300f,
                heightCapped = false,
                zones = tabBar,
                canScrollHorizontally = { false },
                canScrollVertically = { false },
            ),
        )
        assertEquals(CardTouchOwnership.CARD, decider.ownership)
    }

    @Test
    fun activeCardStaysAliveWithinKeepAliveMarginAndHibernatesFarAway() {
        val pool = CardPoolManager()
        val card = CardKey.of("conv:n1:m1:0", 0, "<div>Card</div>")
        val disposed = mutableListOf<CardKey>()
        val viewport = VerticalBounds(200f, 1000f) // height = 800f, default margin = 1200f -> [-1000, 2200]

        pool.registerCandidate(card, depth = 0)
        pool.updateBounds(card, 300f, 600f)
        pool.reconcileVisible(setOf("n1"), limit = 2, viewport = viewport)
        val activation = checkNotNull(pool.activationOf(card))
        assertTrue(pool.mount(card, activation) { disposed += card })

        // Card moves just above the strict viewport (e.g., behind top bar / short scroll): stays alive.
        pool.updateBounds(card, -300f, 100f)
        pool.reconcileVisible(setOf("n1"), limit = 2, viewport = viewport)
        assertTrue(pool.isActive(card))
        assertEquals(activation, pool.activationOf(card))
        assertTrue(disposed.isEmpty())

        // Card moves far beyond the keep-alive margin: hibernates and disposes mount.
        pool.updateBounds(card, -1600f, -1200f)
        pool.reconcileVisible(setOf("n1"), limit = 2, viewport = viewport)
        assertFalse(pool.isActive(card))
        assertEquals(listOf(card), disposed)
    }

    @Test
    fun imeViewportShrinkPreservesActiveCardsEvenWhenPushedOffscreen() {
        val pool = CardPoolManager()
        val card = CardKey.of("conv:n1:m1:0", 0, "<div>Card</div>")
        val disposed = mutableListOf<CardKey>()
        val nodeIndex = mapOf("n0" to 0, "n1" to 1, "n2" to 2)
        val activeMessages = setOf("m0", "m1", "m2")

        pool.registerCandidate(card, depth = 1)
        pool.updateBounds(card, 300f, 700f)
        pool.reconcileVisible(
            visibleNodeIds = setOf("n1", "n2"),
            limit = 2,
            viewport = VerticalBounds(200f, 1800f),
            nodeIndexById = nodeIndex,
            activeMessageIds = activeMessages,
        )
        val activation = checkNotNull(pool.activationOf(card))
        assertTrue(pool.mount(card, activation) { disposed += card })

        // IME pops up while editing n2: viewport shrinks and LazyColumn recycles n1 off-screen.
        pool.detachCandidate(card)
        pool.reconcileVisible(
            visibleNodeIds = setOf("n2"),
            limit = 2,
            viewport = VerticalBounds(200f, 950f),
            keepAliveMarginPx = 2400f,
            nodeIndexById = nodeIndex,
            activeMessageIds = activeMessages,
            preserveActiveDuringIme = true,
        )
        assertTrue(pool.isActive(card))
        assertTrue(pool.isDetached(card))
        assertEquals(activation, pool.activationOf(card))
        assertTrue(disposed.isEmpty())

        // IME closes and n1 re-enters composition with the exact same activation token.
        pool.registerCandidate(card, depth = 1)
        pool.updateBounds(card, 300f, 700f)
        pool.reconcileVisible(
            visibleNodeIds = setOf("n1", "n2"),
            limit = 2,
            viewport = VerticalBounds(200f, 1800f),
            nodeIndexById = nodeIndex,
            activeMessageIds = activeMessages,
            preserveActiveDuringIme = false,
        )
        assertTrue(pool.isActive(card))
        assertFalse(pool.isDetached(card))
        assertEquals(activation, pool.activationOf(card))
        assertTrue(disposed.isEmpty())
    }

    @Test
    fun detachedActiveCardSurvivesNearbyScrollAndHibernatesWhenFarAway() {
        val pool = CardPoolManager()
        val card = CardKey.of("conv:n1:m1:0", 0, "<div>Card</div>")
        val disposed = mutableListOf<CardKey>()
        val nodeIndex = (0..12).associate { "n$it" to it }
        val activeMessages = (0..12).map { "m$it" }.toSet()
        val viewport = VerticalBounds(200f, 1200f)

        pool.registerCandidate(card, depth = 11)
        pool.updateBounds(card, 300f, 600f)
        pool.reconcileVisible(
            visibleNodeIds = setOf("n1", "n2"),
            limit = 2,
            viewport = viewport,
            nodeIndexById = nodeIndex,
            activeMessageIds = activeMessages,
            keepAliveNodeDistance = 4,
        )
        val activation = checkNotNull(pool.activationOf(card))
        assertTrue(pool.mount(card, activation) { disposed += card })

        // Scrolled 4 nodes away (within keepAliveNodeDistance = 4): stays alive detached.
        pool.detachCandidate(card)
        pool.reconcileVisible(
            visibleNodeIds = setOf("n5", "n6"),
            limit = 2,
            viewport = viewport,
            nodeIndexById = nodeIndex,
            activeMessageIds = activeMessages,
            keepAliveNodeDistance = 4,
        )
        assertTrue(pool.isActive(card))
        assertTrue(pool.isDetached(card))
        assertTrue(disposed.isEmpty())

        // Scrolled 5 nodes away (beyond keepAliveNodeDistance = 4): hibernates and disposes.
        pool.reconcileVisible(
            visibleNodeIds = setOf("n6", "n7"),
            limit = 2,
            viewport = viewport,
            nodeIndexById = nodeIndex,
            activeMessageIds = activeMessages,
            keepAliveNodeDistance = 4,
        )
        assertFalse(pool.isActive(card))
        assertFalse(pool.isDetached(card))
        assertEquals(listOf(card), disposed)
    }

    @Test
    fun detachedCardIsReleasedImmediatelyWhenDeletedOrBranchSwitched() {
        val pool = CardPoolManager()
        val cardA = CardKey.of("conv:n1:m1a:0", 0, "<div>A</div>")
        val cardB = CardKey.of("conv:n2:m2:0", 0, "<div>B</div>")
        val disposed = mutableListOf<CardKey>()
        val viewport = VerticalBounds(0f, 1000f)

        pool.registerCandidate(cardA, depth = 1)
        pool.registerCandidate(cardB, depth = 0)
        pool.updateBounds(cardA, 100f, 300f)
        pool.updateBounds(cardB, 400f, 600f)
        pool.reconcileVisible(
            visibleNodeIds = setOf("n1", "n2"),
            limit = 2,
            viewport = viewport,
            nodeIndexById = mapOf("n1" to 0, "n2" to 1, "n3" to 2),
            activeMessageIds = setOf("m1a", "m2", "m3"),
        )
        assertTrue(pool.mount(cardA, checkNotNull(pool.activationOf(cardA))) { disposed += cardA })
        assertTrue(pool.mount(cardB, checkNotNull(pool.activationOf(cardB))) { disposed += cardB })

        pool.detachCandidate(cardA)
        pool.detachCandidate(cardB)

        // Branch switch on n1 (m1a -> m1b) and deletion of n2.
        pool.reconcileVisible(
            visibleNodeIds = setOf("n3"),
            limit = 2,
            viewport = viewport,
            nodeIndexById = mapOf("n1" to 0, "n3" to 1),
            activeMessageIds = setOf("m1b", "m3"),
        )
        assertFalse(pool.isActive(cardA))
        assertFalse(pool.isActive(cardB))
        assertEquals(setOf(cardA, cardB), disposed.toSet())
    }

    @Test
    fun visibleAndManualCardsEvictDetachedCardsBeforeOnscreenCards() {
        val pool = CardPoolManager()
        val detachedCard = CardKey.of("conv:n1:m1:0", 0, "<div>Detached</div>")
        val onscreenCard = CardKey.of("conv:n2:m2:0", 0, "<div>Onscreen</div>")
        val manualCard = CardKey.of("conv:n3:m3:0", 0, "<div>Manual</div>")
        val disposed = mutableListOf<CardKey>()
        val nodeIndex = mapOf("n1" to 0, "n2" to 1, "n3" to 2)
        val activeMessages = setOf("m1", "m2", "m3")
        val viewport = VerticalBounds(0f, 1000f)

        pool.registerCandidate(detachedCard, depth = 2)
        pool.registerCandidate(onscreenCard, depth = 1)
        pool.updateBounds(detachedCard, 100f, 300f)
        pool.updateBounds(onscreenCard, 400f, 600f)
        pool.reconcileVisible(
            visibleNodeIds = setOf("n1", "n2"),
            limit = 2,
            viewport = viewport,
            nodeIndexById = nodeIndex,
            activeMessageIds = activeMessages,
        )
        assertTrue(pool.mount(detachedCard, checkNotNull(pool.activationOf(detachedCard))) { disposed += detachedCard })
        assertTrue(pool.mount(onscreenCard, checkNotNull(pool.activationOf(onscreenCard))) { disposed += onscreenCard })

        // Touch detachedCard so it is MORE recent in LRU, then detach it.
        pool.touch(detachedCard)
        pool.detachCandidate(detachedCard)

        // Manually activating a third card evicts the detached off-screen card, keeping the on-screen card.
        pool.activateManual(manualCard, limit = 2, depth = 0)
        assertFalse(pool.isActive(detachedCard))
        assertTrue(pool.isActive(onscreenCard))
        assertTrue(pool.isActive(manualCard))
        assertEquals(listOf(detachedCard), disposed)

        // disposeAll cleans up every remaining mounted card.
        assertTrue(pool.mount(manualCard, checkNotNull(pool.activationOf(manualCard))) { disposed += manualCard })
        pool.disposeAll()
        assertFalse(pool.isActive(onscreenCard))
        assertFalse(pool.isActive(manualCard))
        assertFalse(pool.hasDetachedCards)
        assertEquals(setOf(detachedCard, onscreenCard, manualCard), disposed.toSet())
    }

    @Test
    fun retainedCardReuseSurvivesManualWakeReentryAndRejectsReloadOrDestroyedCards() {
        val pool = CardPoolManager()
        val card = CardKey.of("conv:n1:m1:0", 0, "<div>Card</div>").copy(contentHash = "")
        val webKey = CardWebViewKey(
            card = card,
            allowExternalResources = false,
            interaction = true,
            communityCompat = false,
            conversationId = "conv",
        )
        val nodeIndex = mapOf("n1" to 0, "n2" to 1)
        val activeMessages = setOf("m1", "m2")

        // Manually wake card, detach off-screen, and re-enter composition.
        pool.activateManual(card, limit = 2, depth = 1)
        val activation = checkNotNull(pool.activationOf(card))
        pool.detachCandidate(card)
        assertTrue(pool.hasDetachedCards)
        pool.reconcileVisible(
            visibleNodeIds = setOf("n2"),
            limit = 2,
            viewport = VerticalBounds(0f, 1000f),
            nodeIndexById = nodeIndex,
            activeMessageIds = activeMessages,
        )
        pool.registerCandidate(card, depth = 1)
        assertFalse(pool.hasDetachedCards)

        // Same activation + webKey + reloadEpoch stays reusable even when local Compose attempt resets.
        assertTrue(
            isRetainedCardReusable(
                storedWebKey = webKey,
                storedActivation = activation,
                storedReloadEpoch = 0,
                webKey = webKey,
                activation = pool.activationOf(card),
                reloadEpoch = 0,
                isDestroyed = false,
            ),
        )
        // A retained WebView must never cross a change in its image permissions.
        val restricted = webKey.copy(allowedImageUrls = setOf("https://img.example/avatar"))
        assertFalse(isRetainedCardReusable(webKey, activation, 0, restricted, activation, 0, false))
        assertFalse(isRetainedCardReusable(restricted, activation, 0, webKey, activation, 0, false))
        val changed = restricted.copy(allowedImageUrls = setOf("https://img.example/avatar?v=2"))
        assertFalse(isRetainedCardReusable(restricted, activation, 0, changed, activation, 0, false))
        assertTrue(isRetainedCardReusable(restricted, activation, 0, restricted.copy(), activation, 0, false))
        // Explicit reload epoch bump, destroyed card, or new activation rejects reuse.
        assertFalse(
            isRetainedCardReusable(
                storedWebKey = webKey,
                storedActivation = activation,
                storedReloadEpoch = 0,
                webKey = webKey,
                activation = pool.activationOf(card),
                reloadEpoch = 1,
                isDestroyed = false,
            ),
        )
        assertFalse(
            isRetainedCardReusable(
                storedWebKey = webKey,
                storedActivation = activation,
                storedReloadEpoch = 0,
                webKey = webKey,
                activation = pool.activationOf(card),
                reloadEpoch = 0,
                isDestroyed = true,
            ),
        )
        assertFalse(
            isRetainedCardReusable(
                storedWebKey = webKey,
                storedActivation = activation,
                storedReloadEpoch = 0,
                webKey = webKey,
                activation = Any(),
                reloadEpoch = 0,
                isDestroyed = false,
            ),
        )
    }

    @Test
    fun pruneRemovedMessagePartsReleasesCardsFromDisappearedTextPartsOnly() {
        val pool = CardPoolManager()
        val keptPartCard = CardKey.slot("conv:n2:m2:0", 0)
        val removedPartCard = CardKey.slot("conv:n2:m2:1", 0)
        val otherBranchCard = CardKey.slot("conv:n2:m2_alt:1", 0)

        assertTrue(
            pool.tryActivateImmediately(keptPartCard, limit = 2, depth = 0, scrolling = false, protectedNodeId = "n2")
        )
        assertTrue(
            pool.tryActivateImmediately(
                removedPartCard,
                limit = 2,
                depth = 0,
                scrolling = false,
                protectedNodeId = "n2"
            )
        )
        assertTrue(
            pool.tryActivateImmediately(
                otherBranchCard,
                limit = 2,
                depth = 0,
                scrolling = false,
                protectedNodeId = "n2"
            )
        )
        pool.detachCandidate(removedPartCard)

        val pruned = pool.pruneRemovedMessageParts(
            messagePrefix = "conv:n2:m2",
            activeMessageParts = setOf("conv:n2:m2:0"),
        )
        assertEquals(setOf(removedPartCard), pruned)
        assertTrue(pool.isActive(keptPartCard))
        assertFalse(pool.isActive(removedPartCard))
        assertFalse(pool.isDetached(removedPartCard))
        assertTrue(pool.isActive(otherBranchCard))
    }
}
