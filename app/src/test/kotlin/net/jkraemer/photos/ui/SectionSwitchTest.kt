package net.jkraemer.photos.ui

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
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
}
