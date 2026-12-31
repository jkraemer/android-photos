package net.jkraemer.photos.ui.albums

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import net.jkraemer.photos.immich.ConnectionCheck
import net.jkraemer.photos.immich.ImmichConnection

/**
 * Asks for the Immich server and an API key, and saves them only once
 * [onCheck] finds them working; otherwise the form stays with the reason.
 * [onDisconnect] is null while no connection is stored.
 */
@Composable
fun ConnectionForm(
    initial: ImmichConnection?,
    onCheck: suspend (ImmichConnection) -> ConnectionCheck,
    onSaved: (ImmichConnection) -> Unit,
    onDisconnect: (() -> Unit)?,
    onCancel: () -> Unit,
) {
    var url by rememberSaveable { mutableStateOf(initial?.serverUrl.orEmpty()) }
    // Not saveable: saved state leaves the app's no-backup storage, which is the only place for the key.
    var key by remember { mutableStateOf(initial?.apiKey.orEmpty()) }
    var error by rememberSaveable { mutableStateOf<String?>(null) }
    // Not saveable: a check cut short by rotation must not leave Connect disabled.
    var checking by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    Column(
        Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
    ) {
        Text("Immich server", style = MaterialTheme.typography.headlineSmall)
        OutlinedTextField(
            url,
            onValueChange = { url = it },
            label = { Text("Server URL") },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            key,
            onValueChange = { key = it },
            label = { Text("API key") },
            singleLine = true,
            visualTransformation = PasswordVisualTransformation(),
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
            modifier = Modifier.fillMaxWidth(),
        )
        Text(
            "Create a key in Immich: Account settings → API keys. It needs album.read, asset.read, asset.view, asset.download and stack.read, and asset.delete to delete photos.",
            style = MaterialTheme.typography.bodyMedium,
        )
        error?.let { Text(it, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(
                enabled = !checking,
                onClick = {
                    // Pasted URLs often end in a slash or carry stray spaces; the client appends "/api/…".
                    val candidate = ImmichConnection(url.trim().trimEnd('/'), key.trim())
                    checking = true
                    error = null
                    scope.launch {
                        val result = onCheck(candidate)
                        checking = false
                        error = refusal(result)
                        if (result == ConnectionCheck.Ok) onSaved(candidate)
                    }
                },
            ) { Text("Connect") }
            onDisconnect?.let { TextButton(onClick = it) { Text("Disconnect") } }
            TextButton(onClick = onCancel) { Text("Cancel") }
        }
    }
}

/** Why the form refuses [check]'s connection, null when it works. */
private fun refusal(check: ConnectionCheck): String? = when (check) {
    ConnectionCheck.Ok -> null
    ConnectionCheck.Unreachable -> "Server not reachable"
    ConnectionCheck.KeyRejected -> "API key not accepted"
    ConnectionCheck.MissingPermission -> "The API key lacks a permission"
    is ConnectionCheck.UnsupportedVersion -> "Immich %s is not supported (needs 3.3 or newer)".format(check.version)
}
