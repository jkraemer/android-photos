package net.jkraemer.photos.ui

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import net.jkraemer.photos.DeletionState
import net.jkraemer.photos.core.DeletionPlan

/**
 * What a delete shows for its [state]: a spinner while the server is asked or the delete runs (neither
 * can be dismissed), the confirmation naming the trashes the photos go to, or why nothing was deleted.
 */
@Composable
fun DeletionDialog(state: DeletionState, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    when (state) {
        DeletionState.Idle -> Unit
        DeletionState.Checking -> ProgressDialog("Checking the server…")
        DeletionState.Deleting -> ProgressDialog("Deleting…")
        is DeletionState.Confirming -> AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(if (state.plan.count == 1) "Delete 1 photo?" else "Delete ${state.plan.count} photos?") },
            text = { Text(confirmationBody(state.plan)) },
            confirmButton = { TextButton(onClick = onConfirm) { Text("Delete") } },
            dismissButton = { TextButton(onClick = onDismiss) { Text("Cancel") } },
        )
        is DeletionState.Failed -> AlertDialog(
            onDismissRequest = onDismiss,
            text = { Text(state.message) },
            confirmButton = { TextButton(onClick = onDismiss) { Text("OK") } },
        )
    }
}

private fun confirmationBody(plan: DeletionPlan): String = when {
    plan.serverAssets.isNotEmpty() && plan.phoneFiles.isNotEmpty() ->
        "They go to the Immich trash, and the phone copies to Android's trash."
    plan.serverAssets.isNotEmpty() -> "They go to the Immich trash."
    else -> "They go to Android's trash."
}

@Composable
private fun ProgressDialog(text: String) {
    AlertDialog(
        onDismissRequest = {},
        properties = DialogProperties(dismissOnBackPress = false, dismissOnClickOutside = false),
        confirmButton = {},
        text = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator()
                Text(text, Modifier.padding(start = 16.dp))
            }
        },
    )
}
