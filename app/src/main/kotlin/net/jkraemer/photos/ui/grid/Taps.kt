package net.jkraemer.photos.ui.grid

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput

/**
 * Reports a one-finger tap to [onTap] with where it went down and where it
 * came up. A finger that travels past the touch slop, a second finger, or a
 * pointer some other gesture consumed (the grid scrolling) makes it no tap:
 * the grid scrolls only vertically, so nothing else would stop a sideways
 * drag from ending as a tap. The detector lives for the whole composition, so
 * [onTap] must read current state itself (e.g. through rememberUpdatedState).
 */
fun Modifier.taps(onTap: (down: Offset, up: Offset) -> Unit): Modifier = pointerInput(Unit) {
    awaitEachGesture {
        val down = awaitFirstDown()
        while (true) {
            val event = awaitPointerEvent()
            val change = event.changes.firstOrNull { it.id == down.id } ?: return@awaitEachGesture
            val moved = (change.position - down.position).getDistance() > viewConfiguration.touchSlop
            if (event.changes.size > 1 || moved || event.changes.any { it.isConsumed }) return@awaitEachGesture
            if (change.changedToUp()) {
                change.consume()
                onTap(down.position, change.position)
                return@awaitEachGesture
            }
        }
    }
}
