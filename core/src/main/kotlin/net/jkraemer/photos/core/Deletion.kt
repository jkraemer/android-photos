package net.jkraemer.photos.core

/** A file in the phone's camera roll, by its MediaStore row. */
data class PhoneFile(val mediaStoreId: Long, val kind: MediaKind)

/**
 * What deleting a selection removes: [count] is the number of items the user chose, [serverAssets]
 * go to the Immich trash and [phoneFiles] to Android's. [hasStack] says a stack leader was among
 * them; stacks are the Immich app's to delete, so they add to neither set.
 */
data class DeletionPlan(
    val count: Int,
    val serverAssets: Set<String>,
    val phoneFiles: Set<PhoneFile>,
    val hasStack: Boolean,
)

/**
 * Splits [items] into what goes to which trash. Only a phone item's own file is trashed on the
 * phone: a server item's local twin stays, as it may lie outside the camera roll.
 */
fun deletionPlan(items: List<MediaItem>): DeletionPlan {
    val deletable = items.filter { it.stackCount == null }
    return DeletionPlan(
        count = items.size,
        serverAssets = deletable.mapNotNull { it.serverAssetId }.toSet(),
        phoneFiles = deletable.mapNotNull { it.phoneFile }.toSet(),
        hasStack = deletable.size != items.size,
    )
}

/** The camera-roll file deleting [this] trashes on the phone: a phone item's own, never a server item's local twin. */
val MediaItem.phoneFile: PhoneFile?
    get() = (id as? MediaId.Local)?.let { PhoneFile(it.mediaStoreId, kind) }

private const val RAW_COVER_SUFFIX = ".RAW-01.COVER.jpg"
private const val RAW_ORIGINAL_SUFFIX = ".RAW-02.ORIGINAL.dng"

/** The DNG Google Camera saves beside a RAW shot's cover JPEG, or null for any other name. */
fun rawCompanionName(fileName: String): String? =
    if (fileName.endsWith(RAW_COVER_SUFFIX)) fileName.removeSuffix(RAW_COVER_SUFFIX) + RAW_ORIGINAL_SUFFIX else null
