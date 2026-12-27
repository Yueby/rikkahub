package me.rerere.rikkahub.ui.modifier

import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import kotlin.math.roundToInt

/** 只限制最大高度，短内容按实际高度显示。 */
internal fun Modifier.maxHeightFraction(fraction: Float): Modifier = layout { measurable, constraints ->
    val limits = if (constraints.hasBoundedHeight) {
        val cap = (constraints.maxHeight * fraction.coerceIn(0f, 1f)).roundToInt()
        constraints.copy(maxHeight = cap.coerceAtLeast(constraints.minHeight))
    } else {
        constraints
    }
    val child = measurable.measure(limits)
    layout(child.width, child.height) { child.placeRelative(0, 0) }
}
