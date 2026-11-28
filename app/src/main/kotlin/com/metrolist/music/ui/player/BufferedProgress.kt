/**
 * Metrolist Project (C) 2026
 * Licensed under GPL-3.0 | See git history for contributors
 */

package com.metrolist.music.ui.player

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.ui.Modifier
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.SliderColors
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.metrolist.music.ui.component.PlayerSliderTrack

/** Alpha of the buffered segment, matching the dimmed active track used by the other styles. */
private const val BUFFERED_ALPHA = 0.38f

/**
 * Shades the part of a slider track between the playback position and [bufferedFraction]
 * (0..1 of the track) that can be played without the network.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BufferedOverlay(
    sliderState: SliderState,
    bufferedFraction: Float,
    colors: SliderColors,
    startGap: androidx.compose.ui.unit.Dp,
    modifier: Modifier = Modifier,
) {
    val range = sliderState.valueRange
    val span = range.endInclusive - range.start
    val valueFraction =
        if (span <= 0f) 0f else ((sliderState.value - range.start) / span).coerceIn(0f, 1f)
    val color = colors.activeTrackColor.copy(alpha = BUFFERED_ALPHA)
    Canvas(modifier) {
        val isRtl = layoutDirection == LayoutDirection.Rtl
        val startX = size.width * valueFraction + startGap.toPx()
        val endX = size.width * bufferedFraction.coerceIn(0f, 1f)
        if (endX <= startX) return@Canvas
        val left = if (isRtl) size.width - endX else startX
        val width = endX - startX
        drawRoundRect(
            color = color,
            topLeft = Offset(left, 0f),
            size = Size(width, size.height),
            cornerRadius = CornerRadius(size.height / 2f),
        )
    }
}

/** Stock Material 3 track with the buffered segment drawn on top of the inactive part. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BufferedDefaultSliderTrack(
    sliderState: SliderState,
    bufferedFraction: Float,
    colors: SliderColors,
) {
    Box {
        SliderDefaults.Track(sliderState = sliderState, colors = colors)
        BufferedOverlay(sliderState, bufferedFraction, colors, startGap = 10.dp, modifier = Modifier.matchParentSize())
    }
}

/** The slim player track with the buffered segment drawn on top of the inactive part. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun BufferedSlimSliderTrack(
    sliderState: SliderState,
    bufferedFraction: Float,
    colors: SliderColors,
) {
    Box {
        PlayerSliderTrack(sliderState = sliderState, colors = colors)
        BufferedOverlay(sliderState, bufferedFraction, colors, startGap = 0.dp, modifier = Modifier.matchParentSize())
    }
}
