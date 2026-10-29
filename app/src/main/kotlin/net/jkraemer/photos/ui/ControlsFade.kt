package net.jkraemer.photos.ui

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.statusBars
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import net.jkraemer.photos.core.alphaUnderControls

// How far above the controls scrolling text starts to fade.
private val FADE_DISTANCE = 24.dp

/**
 * Fades this scrolling text out as it moves up towards controls
 * [controlsHeight] tall under the status bar, so it never runs under them.
 */
@Composable
fun Modifier.fadesUnderControls(controlsHeight: Dp): Modifier {
    val density = LocalDensity.current
    val controlsBottom = WindowInsets.statusBars.getTop(density) + with(density) { controlsHeight.toPx() }
    val fadeDistance = with(density) { FADE_DISTANCE.toPx() }
    // Written after layout, read while drawing: a scroll redraws the fade without recomposing.
    val top = remember { mutableFloatStateOf(Float.MAX_VALUE) }
    return onGloballyPositioned { top.floatValue = it.positionInRoot().y }
        .graphicsLayer { alpha = alphaUnderControls(top.floatValue, controlsBottom, fadeDistance) }
}
