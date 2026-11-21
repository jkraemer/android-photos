package net.jkraemer.photos.ui.grid

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Reports a one-finger tap to [onTap] with where it went down and where it
 * came up. Given [onLongPress], a finger held down for the long-press timeout
 * goes to it instead, with where it went down. A finger that travels past
 * the touch slop, a second finger, or a pointer some other gesture consumed
 * (the grid scrolling, or stopping a fling) makes it neither: the grid scrolls
 * only vertically, so nothing else would stop a sideways drag from ending as a
 * tap. The detector lives for the whole composition, restarting only when
 * [onLongPress] comes or goes, so both must read current state themselves
 * (e.g. through rememberUpdatedState).
 */
fun Modifier.taps(
    onTap: (down: Offset, up: Offset) -> Unit,
    onLongPress: ((Offset) -> Unit)? = null,
): Modifier = pointerInput(onLongPress != null) {
    awaitEachGesture {
        val down = awaitFirstDown()
        if (onLongPress == null) {
            awaitTap(down, onTap)
        } else {
            // Null when the finger is still down, within the slop, as the timeout runs out.
            val ended = withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) { awaitTap(down, onTap) }
            if (ended == null) onLongPress(down.position)
        }
    }
}

/** Follows the finger that went [down] until it comes up as a tap, reported to [onTap], or turns out to be none. */
private suspend fun AwaitPointerEventScope.awaitTap(down: PointerInputChange, onTap: (down: Offset, up: Offset) -> Unit) {
    while (true) {
        val event = awaitPointerEvent()
        val change = event.changes.firstOrNull { it.id == down.id } ?: return
        val moved = (change.position - down.position).getDistance() > viewConfiguration.touchSlop
        if (event.changes.size > 1 || moved || event.changes.any { it.isConsumed }) return
        if (change.changedToUp()) {
            change.consume()
            onTap(down.position, change.position)
            return
        }
    }
}
