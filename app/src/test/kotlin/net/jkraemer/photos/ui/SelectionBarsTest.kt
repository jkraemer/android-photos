package net.jkraemer.photos.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SelectionBarsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `top bar shows the count and ends the selection`() {
        var ended = 0
        compose.setContent { SelectionTopBar(count = 3, onEnd = { ended++ }) }
        compose.onNodeWithText("3 selected").assertIsDisplayed()
        compose.onNodeWithContentDescription("End selection").performClick()
        assertEquals(1, ended)
    }

    @Test fun `bottom bar shares and deletes`() {
        var shared = 0
        var deleted = 0
        compose.setContent {
            SelectionBottomBar(onShare = { shared++ }, onDelete = { deleted++ }, deleteBlockedByStack = false, shareProgress = null)
        }
        compose.onNodeWithText("Share").performClick()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(1, shared)
        assertEquals(1, deleted)
    }

    @Test fun `bottom bar without a delete action has no Delete`() {
        compose.setContent {
            SelectionBottomBar(onShare = {}, onDelete = null, deleteBlockedByStack = false, shareProgress = null)
        }
        compose.onNodeWithText("Share").assertIsDisplayed()
        compose.onNodeWithText("Delete").assertDoesNotExist()
    }

    @Test fun `a stack disables Delete and says why`() {
        var deleted = 0
        compose.setContent {
            SelectionBottomBar(onShare = {}, onDelete = { deleted++ }, deleteBlockedByStack = true, shareProgress = null)
        }
        compose.onNodeWithText("Delete").assertIsNotEnabled()
        compose.onNodeWithText("Stacks are deleted in the Immich app").assertIsDisplayed()
        assertEquals(0, deleted)
    }

    @Test fun `no stack note without a stack`() {
        compose.setContent {
            SelectionBottomBar(onShare = {}, onDelete = {}, deleteBlockedByStack = false, shareProgress = null)
        }
        compose.onNodeWithText("Stacks are deleted in the Immich app").assertDoesNotExist()
        compose.onNodeWithText("Share").assertIsEnabled()
    }

    @Test fun `a download in progress shows its progress and disables Share`() {
        compose.setContent {
            SelectionBottomBar(onShare = {}, onDelete = {}, deleteBlockedByStack = false, shareProgress = 2 to 5)
        }
        compose.onNodeWithText("Downloading 2 of 5").assertIsDisplayed()
        compose.onNodeWithText("Share").assertIsNotEnabled()
    }
}
