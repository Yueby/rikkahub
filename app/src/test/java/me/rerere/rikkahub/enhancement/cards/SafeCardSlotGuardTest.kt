package me.rerere.rikkahub.enhancement.cards

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SafeCardSlotGuardTest {
    @Test
    fun allowsPlacementOnlyWhenVisibleMatchingTokenAndAttached() {
        val token = Any()
        val guard = CardSlotGuardState(visible = true, slotToken = token)
        val attach = CardSlotAttachToken().apply { attached = true }

        assertTrue(shouldPlaceCardSlot(guard, token, attach))
    }

    @Test
    fun blocksStalePlacementWhenCollapsedOrTokenChangedOrDetached() {
        val initialToken = Any()
        val nextToken = Any()
        val attach = CardSlotAttachToken().apply { attached = true }

        val collapsedGuard = CardSlotGuardState(visible = false, slotToken = initialToken)
        assertFalse(shouldPlaceCardSlot(collapsedGuard, initialToken, attach))

        val swappedGuard = CardSlotGuardState(visible = true, slotToken = nextToken)
        assertFalse(shouldPlaceCardSlot(swappedGuard, initialToken, attach))

        val activeGuard = CardSlotGuardState(visible = true, slotToken = initialToken)
        attach.attached = false
        assertFalse(shouldPlaceCardSlot(activeGuard, initialToken, attach))
        assertFalse(shouldPlaceCardSlot(activeGuard, initialToken, null))
    }
}
