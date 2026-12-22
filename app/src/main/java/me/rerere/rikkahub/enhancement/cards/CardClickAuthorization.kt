package me.rerere.rikkahub.enhancement.cards

import java.util.concurrent.atomic.AtomicLong

internal class CardClickAuthorization(private val touchSlopPx: Float) {
    private val lastUserInteractionMs = AtomicLong(-1L)
    private var downRawX = 0f
    private var downRawY = 0f
    private var clickPending = false

    fun down(rawX: Float, rawY: Float) {
        cancel()
        downRawX = rawX
        downRawY = rawY
        clickPending = true
    }

    fun move(rawX: Float, rawY: Float) {
        val dx = rawX - downRawX
        val dy = rawY - downRawY
        if (clickPending && dx * dx + dy * dy > touchSlopPx * touchSlopPx) cancel()
    }

    fun up(rawX: Float, rawY: Float, now: Long) {
        move(rawX, rawY)
        if (clickPending) lastUserInteractionMs.set(now)
        clickPending = false
    }

    fun cancel() {
        clickPending = false
        lastUserInteractionMs.set(-1L)
    }

    fun consume(now: Long, windowMs: Long): Boolean {
        val lastInteraction = lastUserInteractionMs.getAndSet(-1L)
        return lastInteraction >= 0L && now - lastInteraction in 0L..windowMs
    }
}
