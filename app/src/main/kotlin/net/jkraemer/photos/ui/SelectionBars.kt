package net.jkraemer.photos.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** The top bar's height under the status bar, which a floating date stays below. */
val SELECTION_TOP_BAR_HEIGHT = 48.dp

/**
 * Both bars over a grid while [count] photos are selected: the top bar at the top, the bottom bar
 * where the section switch would be; the parameters are theirs.
 */
@Composable
fun BoxScope.SelectionBars(
    count: Int,
    onEnd: () -> Unit,
    onShare: () -> Unit,
    onDelete: (() -> Unit)?,
    deleteBlockedByStack: Boolean,
    shareProgress: Pair<Int, Int>?,
) {
    SelectionTopBar(count, onEnd, Modifier.align(Alignment.TopStart))
    SelectionBottomBar(onShare, onDelete, deleteBlockedByStack, shareProgress, Modifier.align(Alignment.BottomStart))
}

/** The bar over the grid while photos are selected: the count, and a way out of the selection. */
@Composable
fun SelectionTopBar(count: Int, onEnd: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier
            .fillMaxWidth()
            .background(Color.Black.copy(alpha = 0.5f))
            .windowInsetsPadding(WindowInsets.statusBars)
            .height(SELECTION_TOP_BAR_HEIGHT),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onEnd) {
            Icon(Icons.Filled.Close, contentDescription = "End selection", tint = Color.White)
        }
        Text("$count selected", color = Color.White)
    }
}

/**
 * The pill above the navigation bar while photos are selected. [onDelete] null leaves Delete out
 * (albums never delete); [deleteBlockedByStack] keeps it but disabled with the reason, since stacks
 * are the Immich app's to delete. [shareProgress] is downloaded to total while a share fetches
 * server photos, and disables Share meanwhile.
 */
@Composable
fun SelectionBottomBar(
    onShare: () -> Unit,
    onDelete: (() -> Unit)?,
    deleteBlockedByStack: Boolean,
    shareProgress: Pair<Int, Int>?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .windowInsetsPadding(WindowInsets.navigationBars)
            .padding(horizontal = 12.dp, vertical = 12.dp)
            .clip(RoundedCornerShape(24.dp))
            .background(Color(0xCC2A2A2A))
            .padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        if (shareProgress != null) {
            Text("Downloading ${shareProgress.first} of ${shareProgress.second}", color = Color.White, fontSize = 12.sp)
        }
        if (onDelete != null && deleteBlockedByStack) {
            Text("Stacks are deleted in the Immich app", color = Color.White, fontSize = 12.sp)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            BarButton("Share", Icons.Filled.Share, enabled = shareProgress == null, onClick = onShare)
            if (onDelete != null) {
                BarButton("Delete", Icons.Filled.Delete, enabled = !deleteBlockedByStack, onClick = onDelete)
            }
        }
    }
}

@Composable
private fun BarButton(label: String, icon: ImageVector, enabled: Boolean, onClick: () -> Unit) {
    TextButton(
        onClick = onClick,
        enabled = enabled,
        colors = ButtonDefaults.textButtonColors(contentColor = Color.White, disabledContentColor = Color.White.copy(alpha = 0.4f)),
    ) {
        Icon(icon, contentDescription = null)
        Text(label, Modifier.padding(start = 8.dp))
    }
}
