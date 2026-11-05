package net.jkraemer.photos.ui.detail

import android.content.ClipboardManager
import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertTextEquals
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performFirstLinkClick
import java.time.Instant
import java.time.ZoneId
import java.util.Locale
import net.jkraemer.photos.core.DateLabels
import net.jkraemer.photos.core.GeoPoint
import net.jkraemer.photos.core.InfoFormat
import net.jkraemer.photos.core.InfoText
import net.jkraemer.photos.core.MediaMetadata
import net.jkraemer.photos.core.Presence
import net.jkraemer.photos.item
import net.jkraemer.photos.pixelMetadata
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class InfoPanelTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val labels = DateLabels(Locale.UK, ZoneId.of("Europe/Berlin"))
    private val takenAt = item(1, Instant.parse("2026-10-22T08:00:00Z"))
    private val format = InfoFormat(Locale.UK)
    private val shownOnMap = mutableListOf<GeoPoint>()
    private var showLocationTaps = 0
    private var recogniseTaps = 0
    private val openedLinks = mutableListOf<String>()

    private fun show(
        info: InfoText?,
        placeName: String? = null,
        locationGranted: Boolean = true,
        text: TextRecognition? = TextRecognition.NotRun,
    ) {
        compose.setContent {
            InfoPanel(
                info,
                placeName,
                locationGranted,
                onShowOnMap = { shownOnMap += it },
                onShowLocation = { showLocationTaps++ },
                text = text,
                onRecognise = { recogniseTaps++ },
                onOpenLink = { openedLinks += it },
            )
        }
        compose.waitForIdle()
    }

    @Test fun `shows every line of a full photo`() {
        show(format.text(pixelMetadata, takenAt, labels), placeName = "Burg auf Fehmarn, Germany")
        compose.onNodeWithTag("info-date").assertTextEquals("Thursday · 22 Oct 2026 · 10:00")
        compose.onNodeWithTag("info-file").assertTextEquals("PXL_20261025_025836525.jpg")
        compose.onNodeWithTag("info-camera").assertTextEquals("Google Pixel 10 Pro")
        compose.onNodeWithTag("info-badge").assertTextEquals("JPEG")
        compose.onNodeWithTag("info-lens").assertTextEquals("Back camera — 24 mm ƒ1.68")
        compose.onNodeWithTag("info-dimensions").assertTextEquals("12.5 MP · 4080 × 3072 · 3.0 MB")
        for (entry in listOf("ISO 51", "24 mm", "0 ev", "ƒ1.68", "1/191 s")) {
            compose.onNodeWithText(entry, useUnmergedTree = true).assertExists()
        }
        compose.onNodeWithTag("info-exposure").assertExists()
        compose.onNodeWithTag("info-location").assertExists()
        compose.onNodeWithText("Burg auf Fehmarn, Germany", useUnmergedTree = true).assertExists()
    }

    private fun assertPresenceIcon(presence: Presence, description: String) {
        show(format.text(MediaMetadata("a.png", "image/png"), takenAt.copy(presence = presence), labels))
        compose.onNodeWithTag("info-presence").assertContentDescriptionEquals(description)
    }

    @Test fun `the date card says a backed-up photo is on the phone and in Immich`() =
        assertPresenceIcon(Presence.PHONE_AND_SERVER, "On this phone and in Immich")

    @Test fun `the date card says a local-only photo is only on the phone`() =
        assertPresenceIcon(Presence.PHONE_ONLY, "Only on this phone")

    @Test fun `the date card says a server-only photo is in Immich`() =
        assertPresenceIcon(Presence.SERVER_ONLY, "In Immich")

    @Test fun `a photo of unknown presence shows no presence icon`() {
        show(format.text(MediaMetadata("a.png", "image/png"), takenAt, labels))
        compose.onNodeWithTag("info-presence").assertDoesNotExist()
    }

    @Test fun `missing fields leave their lines out`() {
        show(format.text(MediaMetadata("a.png", "image/png"), takenAt, labels))
        compose.onNodeWithTag("info-date").assertExists()
        compose.onNodeWithTag("info-file").assertTextEquals("a.png")
        compose.onNodeWithTag("info-badge").assertTextEquals("PNG")
        for (tag in listOf("info-camera", "info-lens", "info-dimensions", "info-exposure", "info-location", "info-show-location")) {
            compose.onNodeWithTag(tag).assertDoesNotExist()
        }
    }

    @Test fun `while reading it shows nothing`() {
        show(null)
        compose.onNodeWithTag("info-date").assertDoesNotExist()
        compose.onNodeWithTag("info-file").assertDoesNotExist()
    }

    @Test fun `location shows the place name and opens the map`() {
        show(format.text(pixelMetadata, takenAt, labels), placeName = "Burg auf Fehmarn, Germany")
        compose.onNodeWithTag("info-location").performClick()
        assertEquals(listOf(GeoPoint(54.5021, 11.2312)), shownOnMap)
    }

    @Test fun `location falls back to coordinates`() {
        show(format.text(pixelMetadata, takenAt, labels), placeName = null)
        compose.onNodeWithText("54.5021° N, 11.2312° E", useUnmergedTree = true).assertExists()
        compose.onNodeWithTag("info-location").performClick()
        assertEquals(listOf(GeoPoint(54.5021, 11.2312)), shownOnMap)
    }

    @Test fun `without permission it offers Show location`() {
        show(format.text(pixelMetadata.copy(location = null), takenAt, labels), locationGranted = false)
        compose.onNodeWithTag("info-location").assertDoesNotExist()
        compose.onNodeWithTag("info-show-location").performClick()
        compose.onNodeWithText("Show location", useUnmergedTree = true).assertExists()
        assertEquals(1, showLocationTaps)
    }

    @Test fun `granted without GPS shows no location at all`() {
        show(format.text(pixelMetadata.copy(location = null), takenAt, labels))
        compose.onNodeWithTag("info-location").assertDoesNotExist()
        compose.onNodeWithTag("info-show-location").assertDoesNotExist()
    }

    @Test fun `offers to recognise text`() {
        show(format.text(pixelMetadata, takenAt, labels))
        compose.onNodeWithTag("info-recognise-text").performClick()
        compose.onNodeWithText("Recognise text", useUnmergedTree = true).assertExists()
        assertEquals(1, recogniseTaps)
    }

    @Test fun `no row without recognition`() {
        show(format.text(pixelMetadata, takenAt, labels), text = null)
        compose.onNodeWithTag("info-recognise-text").assertDoesNotExist()
    }

    @Test fun `shows progress while running`() {
        show(format.text(pixelMetadata, takenAt, labels), text = TextRecognition.Running)
        compose.onNodeWithTag("info-text-running").assertExists()
        compose.onNodeWithTag("info-recognise-text").assertDoesNotExist()
    }

    @Test fun `shows the text and opens a tapped number`() {
        show(format.text(pixelMetadata, takenAt, labels), text = TextRecognition.Done("Call Cell No. 09957429369"))
        compose.onNodeWithTag("info-text").assertTextEquals("Call Cell No. 09957429369")
        compose.onNodeWithTag("info-text").performFirstLinkClick()
        assertEquals(listOf("tel:09957429369"), openedLinks)
    }

    @Test fun `copy puts the whole text on the clipboard`() {
        show(format.text(pixelMetadata, takenAt, labels), text = TextRecognition.Done("A\nB"))
        compose.onNodeWithTag("info-text-copy").performClick()
        compose.waitForIdle()
        val clipboard = compose.activity.getSystemService(ClipboardManager::class.java)
        assertEquals("A\nB", clipboard.primaryClip!!.getItemAt(0).text.toString())
    }

    @Test fun `says when there is no text`() {
        show(format.text(pixelMetadata, takenAt, labels), text = TextRecognition.Done(""))
        compose.onNodeWithTag("info-text-none").assertTextEquals("No text found")
    }

    @Test fun `says when recognition failed`() {
        show(format.text(pixelMetadata, takenAt, labels), text = TextRecognition.Failed)
        compose.onNodeWithTag("info-text-failed").assertTextEquals("Couldn't recognise the text")
    }
}
