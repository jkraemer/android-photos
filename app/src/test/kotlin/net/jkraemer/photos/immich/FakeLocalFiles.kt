package net.jkraemer.photos.immich

import kotlinx.coroutines.flow.MutableSharedFlow
import net.jkraemer.photos.core.LocalFile

class FakeLocalFiles(var files: List<LocalFile> = emptyList()) : LocalFiles {
    val changed = MutableSharedFlow<Unit>(extraBufferCapacity = 8)
    var asked = 0
    var listed = 0

    override suspend fun named(names: Collection<String>): List<LocalFile> {
        asked++
        return files.filter { it.displayName in names }
    }

    override suspend fun all(): List<LocalFile> {
        listed++
        return files
    }

    override fun changes() = changed
}
