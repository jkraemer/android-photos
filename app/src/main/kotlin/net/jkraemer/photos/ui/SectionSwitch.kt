package net.jkraemer.photos.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

enum class Section { LIBRARY, ALBUMS }

/**
 * The floating Library | Albums pill at the bottom left, above the
 * navigation bar. Each button is an icon over a small label; the selected
 * one is highlighted.
 */
@Composable
fun SectionSwitch(section: Section, onSelect: (Section) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(start = 12.dp, bottom = 12.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xCC2A2A2A))
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        SectionButton(PhotoLibraryIcon, "Library", section == Section.LIBRARY, "section-library") { onSelect(Section.LIBRARY) }
        SectionButton(PhotoAlbumIcon, "Albums", section == Section.ALBUMS, "section-albums") { onSelect(Section.ALBUMS) }
    }
}

@Composable
private fun SectionButton(icon: ImageVector, label: String, selected: Boolean, tag: String, onClick: () -> Unit) {
    val tint = if (selected) Color(0xFF6FB0FF) else Color.White
    Column(
        Modifier
            .testTag(tag)
            .clip(RoundedCornerShape(21.dp))
            .background(if (selected) Color(0xFF444444) else Color.Transparent)
            .selectable(selected, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 5.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(22.dp))
        // Its own line height: the theme's body line (24sp) would leave a gap under the small label.
        Text(
            label,
            color = tint,
            fontSize = 10.sp,
            lineHeight = 12.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
        )
    }
}

private fun materialIcon(name: String, pathData: String) =
    ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
        .addPath(addPathNodes(pathData), fill = SolidColor(Color.Black))
        .build()

// Material Icons "photo_library", outlined (Icons.Outlined.PhotoLibrary), copied
// to spare the app material-icons-extended for two icons.
private val PhotoLibraryIcon = materialIcon(
    "Outlined.PhotoLibrary",
    "M20 4v12H8V4h12m0-2H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-8.5 9.67l1.69 2.26 " +
        "2.48-3.1L19 15H9zM2 6v14c0 1.1.9 2 2 2h14v-2H4V6H2z",
)

// Material Icons "photo_album", outlined (Icons.Outlined.PhotoAlbum), copied likewise.
private val PhotoAlbumIcon = materialIcon(
    "Outlined.PhotoAlbum",
    "M18,2H6C4.9,2,4,2.9,4,4v16c0,1.1,0.9,2,2,2h12c1.1,0,2-0.9,2-2V4C20,2.9,19.1,2,18,2z M18,20H6V4h5v7l2.5-1.5L16,11V4h2V20 " +
        "z M13.62,13.5L17,18H7l2.38-3.17L11,17L13.62,13.5z",
)
