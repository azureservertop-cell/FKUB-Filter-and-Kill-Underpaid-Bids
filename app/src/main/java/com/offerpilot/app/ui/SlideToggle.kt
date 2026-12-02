package com.offerpilot.app.ui

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * One slot with a knob that slides between the options (like a segmented switch): tap an option, or drag the knob
 * sideways. Replaces a row of separate buttons for a setting with two or three choices.
 */
@Composable
fun <T> SlideToggle(
    options: List<Pair<T, String>>,
    selected: T,
    onSelect: (T) -> Unit,
    segmentWidth: Dp,
    modifier: Modifier = Modifier,
) {
    val index = options.indexOfFirst { it.first == selected }.coerceAtLeast(0)
    val knobX by animateDpAsState(segmentWidth * index, label = "slide-toggle")
    val currentIndex by rememberUpdatedState(index)
    val currentOptions by rememberUpdatedState(options)
    val select by rememberUpdatedState(onSelect)
    var dragX by remember { mutableFloatStateOf(0f) }
    val shape = RoundedCornerShape(50)
    val height = 30.dp

    Box(
        modifier
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceVariant)
            .padding(3.dp)
            .pointerInput(Unit) {
                detectHorizontalDragGestures(
                    onDragStart = { dragX = it.x },
                    onHorizontalDrag = { change, dx ->
                        change.consume()
                        dragX += dx
                        val i = (dragX / segmentWidth.toPx()).toInt().coerceIn(0, currentOptions.size - 1)
                        if (i != currentIndex) select(currentOptions[i].first)
                    },
                )
            }
    ) {
        Box(Modifier.offset(x = knobX).width(segmentWidth).height(height).clip(shape).background(MaterialTheme.colorScheme.primary))
        Row {
            options.forEachIndexed { i, (value, label) ->
                Box(
                    Modifier.width(segmentWidth).height(height)
                        .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onSelect(value) },
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        label, maxLines = 1, style = MaterialTheme.typography.labelLarge,
                        color = if (i == index) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}
