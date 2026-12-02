package com.offerpilot.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.abs
import kotlin.math.roundToInt

/** Tier colours in order: red, yellow, green, blue, purple (same as the overlay). */
private val TIER_COLORS = listOf(Color(0xFFE53935), Color(0xFFFBC02D), Color(0xFF43A047), Color(0xFF1E88E5), Color(0xFF8E24AA))

/** Colour half-way between two neighbouring tiers: orange, lime, teal, violet. */
private val MID_COLORS = listOf(Color(0xFFFB8C00), Color(0xFF9CCC65), Color(0xFF26A69A), Color(0xFF5E4FD1))

private const val GREEN = 2

/**
 * One track for the tier thresholds. [values] are percentages of the driver's own standard, in the order
 * red, yellow, green, blue, purple: the point where each colour starts (and, in colour-wheel mode, where it is pure).
 *
 * The track itself is plain; the stretches between the handles are filled with what the driver will actually see:
 * solid tier colours normally, gradients between neighbouring colours when [wheel] is on. Green is fixed at 100%
 * (exactly the driver's standard) and cannot be dragged. The red handle only matters in colour-wheel mode (below the
 * yellow handle everything is the red tier anyway), so it is shown only then.
 *
 * Nothing is saved while dragging; [onChangeFinished] gets whole percentages when the finger lifts.
 */
@Composable
fun TierSlider(
    values: FloatArray,
    max: Float,
    wheel: Boolean,
    onChangeFinished: (FloatArray) -> Unit,
    modifier: Modifier = Modifier,
) {
    val textMeasurer = rememberTextMeasurer()
    val labelStyle = TextStyle(color = MaterialTheme.colorScheme.onSurface, fontSize = 11.sp, fontWeight = FontWeight.Bold)
    val trackColor = MaterialTheme.colorScheme.outlineVariant
    val ringColor = MaterialTheme.colorScheme.surface

    // One state object for the slider's whole life: the gesture handler is created once and keeps pointing at it.
    var live by remember { mutableStateOf(values.copyOf()) }
    LaunchedEffect(values.toList()) { live = values.copyOf() }
    val curMax by rememberUpdatedState(max)
    val curWheel by rememberUpdatedState(wheel)
    val curFinished by rememberUpdatedState(onChangeFinished)

    /** Handle being dragged; -1 none; -2 touched but not chosen yet (decided by the first movement). */
    var dragging by remember { mutableIntStateOf(-1) }
    var startX by remember { mutableFloatStateOf(0f) }
    val hPad = 16.dp

    Canvas(
        modifier.fillMaxWidth().height(68.dp).pointerInput(Unit) {
            fun finish() {
                if (dragging >= 0) {
                    val rounded = FloatArray(live.size) { live[it].roundToInt().toFloat() }
                    live = rounded
                    curFinished(rounded)
                }
                dragging = -1
            }
            detectHorizontalDragGestures(
                onDragStart = { o -> startX = o.x; dragging = -2 },
                onDragEnd = { finish() },
                onDragCancel = { finish() },
                onHorizontalDrag = { change, dx ->
                    val pad = hPad.toPx()
                    val w = (size.width - 2 * pad).coerceAtLeast(1f)
                    if (dragging == -2) {
                        // Nearest movable handle. When two sit close together, the direction of the first movement
                        // decides: leftwards takes the left one, rightwards the right one, so neither gets stuck.
                        val movable = (0..4).filter { it != GREEN && (it != 0 || curWheel) }
                        fun dist(i: Int) = abs(pad + live[i] / curMax * w - startX)
                        val nearest = movable.minOf { dist(it) }
                        val close = movable.filter { dist(it) <= nearest + 14.dp.toPx() }
                        dragging = if (nearest > 48.dp.toPx()) -1 else if (dx < 0) close.min() else close.max()
                    }
                    val i = dragging
                    if (i >= 0) {
                        change.consume()
                        val v = live.copyOf()
                        val lo = when (i) { 0 -> 0f; 1 -> if (curWheel) v[0] + 1f else 1f; 3 -> 101f; else -> v[3] + 1f }
                        val hi = when (i) { 0 -> v[1] - 1f; 1 -> 99f; 3 -> v[4] - 1f; else -> curMax }
                        v[i] = (v[i] + dx / w * curMax).coerceIn(lo, hi.coerceAtLeast(lo))
                        live = v
                    }
                },
            )
        }
    ) {
        val pad = hPad.toPx()
        val w = size.width - 2 * pad
        val v = live
        fun x(p: Float) = pad + (p / max).coerceIn(0f, 1f) * w
        val cy = size.height - 16.dp.toPx()
        val trackH = 4.dp.toPx()
        val fillH = 10.dp.toPx()

        drawRoundRect(trackColor, Offset(pad, cy - trackH / 2), Size(w, trackH), CornerRadius(trackH / 2))

        fun fill(from: Float, to: Float, colors: List<Color>) {
            if (to - from < 0.5f) return
            drawRect(Brush.horizontalGradient(colors, startX = from, endX = to), Offset(from, cy - fillH / 2), Size(to - from, fillH))
        }
        if (wheel) {
            fill(pad, x(v[0]), listOf(TIER_COLORS[0], TIER_COLORS[0]))
            for (i in 0..3) fill(x(v[i]), x(v[i + 1]), listOf(TIER_COLORS[i], MID_COLORS[i], TIER_COLORS[i + 1]))
            fill(x(v[4]), pad + w, listOf(TIER_COLORS[4], TIER_COLORS[4]))
        } else {
            val edges = floatArrayOf(pad, x(v[1]), x(v[2]), x(v[3]), x(v[4]), pad + w)
            for (i in 0..4) fill(edges[i], edges[i + 1], listOf(TIER_COLORS[i], TIER_COLORS[i]))
        }

        for (i in 0..4) {
            if (i == 0 && !wheel) continue
            val cx = x(v[i])
            val r = if (i == GREEN) 7.dp.toPx() else 10.dp.toPx()
            drawCircle(ringColor, r + 2.dp.toPx(), Offset(cx, cy))
            drawCircle(TIER_COLORS[i], r, Offset(cx, cy))
            if (i == dragging) drawCircle(TIER_COLORS[i].copy(alpha = 0.3f), r + 8.dp.toPx(), Offset(cx, cy), style = Stroke(4.dp.toPx()))
            // Labels alternate between two rows so neighbours don't run into each other.
            val text = textMeasurer.measure("${v[i].roundToInt()}%", labelStyle)
            val lx = (cx - text.size.width / 2f).coerceIn(0f, size.width - text.size.width)
            drawText(text, topLeft = Offset(lx, if (i % 2 == 0) 0f else 15.dp.toPx()))
        }
    }
}
