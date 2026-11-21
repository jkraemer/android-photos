package net.jkraemer.photos.media

import android.content.ContentUris
import android.net.Uri
import android.provider.MediaStore
import net.jkraemer.photos.core.MediaItem
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.PhoneFile
import net.jkraemer.photos.core.mediaStoreId

/**
 * The MediaStore content URI of a local item or a remote item's twin; null
 * when only the server has it. The URI is in the item's own collection:
 * trash requests reject the generic Files URI.
 */
fun localUriOf(item: MediaItem): Uri? = item.mediaStoreId?.let { contentUriOf(it, item.kind) }

/** The MediaStore content URI of the camera-roll [file], in its own collection as for [localUriOf]. */
fun localUriOf(file: PhoneFile): Uri = contentUriOf(file.mediaStoreId, file.kind)

private fun contentUriOf(mediaStoreId: Long, kind: MediaKind): Uri = ContentUris.withAppendedId(
    when (kind) {
        MediaKind.IMAGE -> MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        MediaKind.VIDEO -> MediaStore.Video.Media.EXTERNAL_CONTENT_URI
    },
    mediaStoreId,
)
