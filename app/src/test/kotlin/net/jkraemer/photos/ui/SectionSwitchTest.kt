package net.jkraemer.photos.ui

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.sp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class SectionSwitchTest {
    @get:Rule val compose = createComposeRule()

    @Test fun `shows both sections and selects the tapped one`() {
        val selected = mutableListOf<Section>()
        compose.setContent { SectionSwitch(Section.LIBRARY, onSelect = { selected += it }) }
        compose.onNodeWithText("Library").assertIsDisplayed()
        compose.onNodeWithText("Albums").assertIsDisplayed()
        compose.onNodeWithTag("section-albums").performClick()
        assertEquals(listOf(Section.ALBUMS), selected)
    }

    @Test fun `labels are laid out on a line fit for their small type`() {
        // The app's theme gives body text a 24sp line, which left a gap under the 10sp label.
        // Robolectric's text layout ignores line height, so the label's size cannot show it.
        compose.setContent { MaterialTheme { SectionSwitch(Section.LIBRARY, onSelect = {}) } }
        val layouts = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText("Library", useUnmergedTree = true)
            .fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action!!(layouts)
        assertEquals(12.sp, layouts.single().layoutInput.style.lineHeight)
    }
}
