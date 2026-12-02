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

/**
 * One track for the tier thresholds. [values] are percentages of the driver's own standard, in the order
 * red, yellow, green, blue, purple: the point where each colour starts (and, in colour-wheel mode, where it is pure).
 *
 * Red and purple are the two ends of the track: fixed markers, changed only by typing a number. Yellow, green and
 * blue are handles that can be dragged between them, never past each other.
 *
 * The track itself is plain; the stretches between the points are filled with a gradient from one colour to the next.
 *
 * Nothing is saved while dragging; [onChangeFinished] gets whole percentages when the finger lifts.
 */
@Composable
fun TierSlider(
    values: FloatArray,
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
                    val lo0 = live[0]
                    val span = (live[4] - lo0).coerceAtLeast(1f)
                    if (dragging == -2) {
                        // Nearest handle. When two sit close together, the direction of the first movement decides:
                        // leftwards takes the left one, rightwards the right one, so neither gets stuck.
                        val movable = listOf(1, 2, 3)
                        fun dist(i: Int) = abs(pad + (live[i] - lo0) / span * w - startX)
                        val nearest = movable.minOf { dist(it) }
                        val close = movable.filter { dist(it) <= nearest + 14.dp.toPx() }
                        dragging = if (nearest > 48.dp.toPx()) -1 else if (dx < 0) close.min() else close.max()
                    }
                    val i = dragging
                    if (i >= 0) {
                        change.consume()
                        val v = live.copyOf()
                        val lo = v[i - 1] + 1f
                        val hi = v[i + 1] - 1f
                        v[i] = (v[i] + dx / w * span).coerceIn(lo, hi.coerceAtLeast(lo))
                        live = v
                    }
                },
            )
        }
    ) {
        val pad = hPad.toPx()
        val w = size.width - 2 * pad
        val v = live
        val span = (v[4] - v[0]).coerceAtLeast(1f)
        fun x(p: Float) = pad + ((p - v[0]) / span).coerceIn(0f, 1f) * w
        val cy = size.height - 16.dp.toPx()
        val trackH = 4.dp.toPx()
        val fillH = 10.dp.toPx()

        drawRoundRect(trackColor, Offset(pad, cy - trackH / 2), Size(w, trackH), CornerRadius(trackH / 2))

        fun fill(from: Float, to: Float, colors: List<Color>) {
            if (to - from < 0.5f) return
            drawRect(Brush.horizontalGradient(colors, startX = from, endX = to), Offset(from, cy - fillH / 2), Size(to - from, fillH))
        }
        for (i in 0..3) {
            fill(x(v[i]), x(v[i + 1]), listOf(TIER_COLORS[i], MID_COLORS[i], TIER_COLORS[i + 1]))
        }

        for (i in 0..4) {
            val cx = x(v[i])
            val end = i == 0 || i == 4
            // The two ends are fixed markers (smaller, square-ish); the three in between are round handles.
            val r = if (end) 6.dp.toPx() else 10.dp.toPx()
            if (end) {
                drawRoundRect(ringColor, Offset(cx - r - 2.dp.toPx(), cy - r - 2.dp.toPx()), Size(2 * r + 4.dp.toPx(), 2 * r + 4.dp.toPx()), CornerRadius(4.dp.toPx()))
                drawRoundRect(TIER_COLORS[i], Offset(cx - r, cy - r), Size(2 * r, 2 * r), CornerRadius(3.dp.toPx()))
            } else {
                drawCircle(ringColor, r + 2.dp.toPx(), Offset(cx, cy))
                drawCircle(TIER_COLORS[i], r, Offset(cx, cy))
            }
            if (i == dragging) drawCircle(TIER_COLORS[i].copy(alpha = 0.3f), r + 8.dp.toPx(), Offset(cx, cy), style = Stroke(4.dp.toPx()))
            // Labels alternate between two rows so neighbours don't run into each other.
            val text = textMeasurer.measure("${v[i].roundToInt()}%", labelStyle)
            val lx = (cx - text.size.width / 2f).coerceIn(0f, size.width - text.size.width)
            drawText(text, topLeft = Offset(lx, if (i % 2 == 0) 0f else 15.dp.toPx()))
        }
    }
}
