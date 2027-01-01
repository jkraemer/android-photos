package net.jkraemer.photos.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import net.jkraemer.photos.DeletionState
import net.jkraemer.photos.core.DeletionPlan
import net.jkraemer.photos.core.MediaKind
import net.jkraemer.photos.core.PhoneFile
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class DeletionDialogTest {
    @get:Rule val compose = createComposeRule()

    private val phone = setOf(PhoneFile(1, MediaKind.IMAGE))
    private val server = setOf("a")

    private fun confirming(count: Int, serverAssets: Set<String>, phoneFiles: Set<PhoneFile>) =
        DeletionState.Confirming(DeletionPlan(count, serverAssets, phoneFiles, hasStack = false))

    private fun show(state: DeletionState, onConfirm: () -> Unit = {}, onDismiss: () -> Unit = {}) =
        compose.setContent { DeletionDialog(state, onConfirm, onDismiss) }

    @Test fun `title is singular for one photo`() {
        show(confirming(1, server, phone))
        compose.onNodeWithText("Delete 1 photo?").assertIsDisplayed()
    }

    @Test fun `title counts several photos`() {
        show(confirming(4, server, phone))
        compose.onNodeWithText("Delete 4 photos?").assertIsDisplayed()
    }

    @Test fun `body names both trashes when server and phone are affected`() {
        show(confirming(2, server, phone))
        compose.onNodeWithText("They go to the Immich trash, and the phone copies to Android's trash.").assertIsDisplayed()
    }

    @Test fun `body names the Immich trash for server only`() {
        show(confirming(2, server, emptySet()))
        compose.onNodeWithText("They go to the Immich trash.").assertIsDisplayed()
    }

    @Test fun `body names Android's trash for phone only`() {
        show(confirming(2, emptySet(), phone))
        compose.onNodeWithText("They go to Android's trash.").assertIsDisplayed()
    }

    @Test fun `Delete confirms and Cancel dismisses`() {
        var confirmed = 0
        var dismissed = 0
        show(confirming(2, server, phone), { confirmed++ }, { dismissed++ })
        compose.onNodeWithText("Delete").performClick()
        assertEquals(1, confirmed)
        assertEquals(0, dismissed)
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(1, dismissed)
    }

    @Test fun `a failure shows its message and OK dismisses`() {
        var dismissed = 0
        show(DeletionState.Failed("The server couldn't be reached or answered with an error. Nothing was deleted."), onDismiss = { dismissed++ })
        compose.onNodeWithText("The server couldn't be reached or answered with an error. Nothing was deleted.").assertIsDisplayed()
        compose.onNodeWithText("OK").performClick()
        assertEquals(1, dismissed)
    }

    @Test fun `checking shows its text and no buttons`() {
        show(DeletionState.Checking)
        compose.onNodeWithText("Checking the server…").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertDoesNotExist()
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNodeWithText("OK").assertDoesNotExist()
    }

    @Test fun `deleting shows its text and no buttons`() {
        show(DeletionState.Deleting)
        compose.onNodeWithText("Deleting…").assertIsDisplayed()
        compose.onNodeWithText("OK").assertDoesNotExist()
    }

    @Test fun `idle shows nothing`() {
        show(DeletionState.Idle)
        compose.onNodeWithText("Cancel").assertDoesNotExist()
        compose.onNodeWithText("Checking the server…").assertDoesNotExist()
    }
}
