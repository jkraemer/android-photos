package net.jkraemer.photos.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.unit.dp

// The project has only material-icons-core, so these Material Icons paths
// (Apache 2.0, google/material-design-icons) are copied instead of pulling in
// material-icons-extended for a handful of icons.
fun materialIcon(name: String, pathData: String) =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(pathData), fill = SolidColor(Color.Black))
        .build()

// Material Icons "photo_library", outlined (Icons.Outlined.PhotoLibrary).
val PhotoLibraryIcon = materialIcon(
    "Outlined.PhotoLibrary",
    "M20 4v12H8V4h12m0-2H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-8.5 9.67l1.69 2.26 " +
        "2.48-3.1L19 15H9zM2 6v14c0 1.1.9 2 2 2h14v-2H4V6H2z",
)

// Material Icons "photo_album", outlined (Icons.Outlined.PhotoAlbum).
val PhotoAlbumIcon = materialIcon(
    "Outlined.PhotoAlbum",
    "M18,2H6C4.9,2,4,2.9,4,4v16c0,1.1,0.9,2,2,2h12c1.1,0,2-0.9,2-2V4C20,2.9,19.1,2,18,2z M18,20H6V4h5v7l2.5-1.5L16,11V4h2V20 " +
        "z M13.62,13.5L17,18H7l2.38-3.17L11,17L13.62,13.5z",
)

/** Material Icons "cloud_off", filled: the photo is on the phone only. */
val CloudOffIcon = materialIcon(
    "Filled.CloudOff",
    "M19.35 10.04C18.67 6.59 15.64 4 12 4c-1.48 0-2.85.43-4.01 1.17l1.46 1.46C10.21 6.23 11.08 6 12 6c3.04 0 5.5 2.46 " +
        "5.5 5.5v.5H19c1.66 0 3 1.34 3 3 0 1.13-.64 2.11-1.56 2.62l1.45 1.45C23.16 18.16 24 16.68 24 15c0-2.64-2.05-4.78-4.65-4.96z" +
        "M3 5.27l2.75 2.74C2.56 8.15 0 10.77 0 14c0 3.31 2.69 6 6 6h11.73l2 2L21 20.73 4.27 4 3 5.27z" +
        "M7.73 10l8 8H6c-2.21 0-4-1.79-4-4s1.79-4 4-4h1.73z",
)

/** Material Icons "cloud_done", filled: the photo is on the phone and in Immich. */
val CloudDoneIcon = materialIcon(
    "Filled.CloudDone",
    "M19.35 10.04C18.67 6.59 15.64 4 12 4 9.11 4 6.6 5.64 5.35 8.04 2.34 8.36 0 10.91 0 14c0 3.31 2.69 6 6 6h13c2.76 0 5-2.24 " +
        "5-5 0-2.64-2.05-4.78-4.65-4.96zM10 17l-3.5-3.5 1.41-1.41L10 14.17 15.18 9l1.41 1.41L10 17z",
)

/** Material Icons "cloud", filled: the photo is in Immich only. */
val CloudIcon = materialIcon(
    "Filled.Cloud",
    "M19.35 10.04C18.67 6.59 15.64 4 12 4 9.11 4 6.6 5.64 5.35 8.04 2.34 8.36 0 10.91 0 14c0 3.31 2.69 6 6 6h13c2.76 0 5-2.24 " +
        "5-5 0-2.64-2.05-4.78-4.65-4.96z",
)

/** Material Icons "filter_none", filled: two overlapping squares for a stack. */
val StackIcon = materialIcon(
    "Filled.FilterNone",
    "M3 5H1v16c0 1.1.9 2 2 2h16v-2H3V5zm18-4H7c-1.1 0-2 .9-2 2v14c0 1.1.9 2 2 2h14c1.1 0 2-.9 2-2V3c0-1.1-.9-2-2-2zm0 16H7V3h14v14z",
)
