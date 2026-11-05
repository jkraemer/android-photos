package net.jkraemer.photos

import java.time.ZoneOffset
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.Timeline
import net.jkraemer.photos.media.MediaRepository

/** A camera roll whose contents the test sets directly, in the order given, said to be in UTC. */
class FakeMediaRepository(initial: List<MediaItem>) : MediaRepository {
    private val items = MutableStateFlow(initial)

    override fun timeline(): Flow<Timeline> = items.map { Timeline(it, ZoneOffset.UTC) }

    fun set(items: List<MediaItem>) {
        this.items.value = items
    }
}
