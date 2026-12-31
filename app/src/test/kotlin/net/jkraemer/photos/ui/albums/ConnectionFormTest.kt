package net.jkraemer.photos.ui.albums

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import net.jkraemer.photos.core.ServerVersion
import net.jkraemer.photos.immich.ConnectionCheck
import net.jkraemer.photos.immich.ImmichConnection
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConnectionFormTest {
    @get:Rule val compose = createComposeRule()
    private val checked = mutableListOf<ImmichConnection>()
    private val saved = mutableListOf<ImmichConnection>()
    private val events = mutableListOf<String>()

    private fun show(
        answer: ConnectionCheck,
        initial: ImmichConnection? = null,
        onDisconnect: (() -> Unit)? = null,
    ) = compose.setContent {
        ConnectionForm(
            initial,
            onCheck = { checked += it; answer },
            onSaved = { saved += it },
            onDisconnect = onDisconnect,
            onCancel = { events += "cancel" },
        )
    }

    private fun connect(url: String = " https://immich.areca.cx/ ", key: String = "secret-key") {
        compose.onNodeWithText("Server URL").performTextInput(url)
        compose.onNodeWithText("API key").performTextInput(key)
        compose.onNodeWithText("Connect").performClick()
    }

    @Test fun `explains where the key comes from`() {
        show(ConnectionCheck.Ok)
        compose.onNodeWithText(
            "Create a key in Immich: Account settings → API keys. It needs album.read, asset.read, asset.view, asset.download and stack.read, and asset.delete to delete photos.",
        ).assertIsDisplayed()
    }

    @Test fun `a working connection is saved with the URL trimmed`() {
        show(ConnectionCheck.Ok)
        connect()
        compose.waitUntil(5_000) { saved.isNotEmpty() }
        assertEquals(listOf(ImmichConnection("https://immich.areca.cx", "secret-key")), checked)
        assertEquals(checked, saved)
    }

    private fun assertRefused(answer: ConnectionCheck, message: String) {
        show(answer)
        connect()
        compose.waitUntil(5_000) { checked.isNotEmpty() }
        compose.onNodeWithText(message).assertIsDisplayed()
        compose.onNodeWithText("Connect").assertIsDisplayed()
        assertEquals(emptyList<ImmichConnection>(), saved)
    }

    @Test fun `an unreachable server is refused`() = assertRefused(ConnectionCheck.Unreachable, "Server not reachable")

    @Test fun `a rejected key is refused`() = assertRefused(ConnectionCheck.KeyRejected, "API key not accepted")

    @Test fun `a key without a needed permission is refused`() =
        assertRefused(ConnectionCheck.MissingPermission, "The API key lacks a permission")

    @Test fun `an unsupported server version is refused with its version`() = assertRefused(
        ConnectionCheck.UnsupportedVersion(ServerVersion(2, 9, 1)),
        "Immich 2.9.1 is not supported (needs 3.3 or newer)",
    )

    @Test fun `opens with the stored connection and offers to disconnect`() {
        show(ConnectionCheck.Ok, ImmichConnection("https://immich.areca.cx", "secret-key"), onDisconnect = { events += "disconnect" })
        compose.onNodeWithText("https://immich.areca.cx").assertIsDisplayed()
        compose.onNodeWithText("Disconnect").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("disconnect", "cancel"), events)
    }

    @Test fun `recreation keeps the typed URL but not the key, which stays out of saved state`() {
        val restoration = StateRestorationTester(compose)
        restoration.setContent {
            ConnectionForm(null, onCheck = { checked += it; ConnectionCheck.Unreachable }, onSaved = {}, onDisconnect = null, onCancel = {})
        }
        compose.onNodeWithText("Server URL").performTextInput("https://immich.areca.cx")
        compose.onNodeWithText("API key").performTextInput("secret-key")
        restoration.emulateSavedInstanceStateRestore()
        compose.onNodeWithText("Connect").performClick()
        compose.waitUntil(5_000) { checked.isNotEmpty() }
        assertEquals(listOf(ImmichConnection("https://immich.areca.cx", "")), checked)
    }

    @Test fun `without a stored connection there is nothing to disconnect`() {
        show(ConnectionCheck.Ok)
        compose.onNodeWithText("Disconnect").assertDoesNotExist()
    }
}
