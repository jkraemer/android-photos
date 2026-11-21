package net.jkraemer.photos

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import net.jkraemer.photos.core.MediaId
import net.jkraemer.photos.core.Timeline

/** The items ticked in a grid. Held by a view model so it survives rotation. */
class Selection {
    private val _selected = MutableStateFlow<Set<MediaId>?>(null)

    /** The ticked items; null when not selecting, never empty. */
    val selected: StateFlow<Set<MediaId>?> = _selected.asStateFlow()

    fun start(id: MediaId) {
        _selected.value = setOf(id)
    }

    /** Ticks or unticks [id]; unticking the last one ends selecting. */
    fun toggle(id: MediaId) {
        val current = _selected.value ?: return
        _selected.value = (if (id in current) current - id else current + id).ifEmpty { null }
    }

    fun end() {
        _selected.value = null
    }

    /** Unticks items that are no longer there; selecting ends when none is left. */
    fun keepOnly(ids: Set<MediaId>) {
        val current = _selected.value ?: return
        _selected.value = current.intersect(ids).ifEmpty { null }
    }

    /** Unticks items that are not in [timeline]. */
    fun keepOnly(timeline: Timeline) = keepOnly(timeline.items.mapTo(HashSet()) { it.id })
}
