package me.rerere.rikkahub.ui.floating

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TouchSegmentTest {
    private fun intersects(x: Float, y: Float, toX: Float = x, toY: Float = y) =
        touchSegmentIntersectsRect(x, y, toX, toY, left = 100, top = 200, right = 150, bottom = 250, marginPx = 24f)

    @Test
    fun `clicks include the safety margin and its boundary`() {
        assertTrue(intersects(120f, 220f))
        assertTrue(intersects(90f, 220f))
        assertTrue(intersects(174f, 274f))
        assertFalse(intersects(75f, 220f))
        assertFalse(intersects(120f, 275f))
    }

    @Test
    fun `swipes cross in either direction or just touch a corner`() {
        assertTrue(intersects(0f, 100f, 250f, 350f))
        assertTrue(intersects(250f, 350f, 0f, 100f))
        assertTrue(intersects(0f, 252f, 152f, 100f))
        assertTrue(intersects(120f, 300f, 120f, 0f))
        assertTrue(intersects(0f, 176f, 300f, 176f))
    }

    @Test
    fun `swipes miss even when the bounding boxes overlap or the extended line would cross`() {
        assertFalse(intersects(0f, 175f, 300f, 175f))
        assertFalse(intersects(0f, 250f, 150f, 100f))
        assertFalse(intersects(120f, 0f, 120f, 100f))
    }
}
