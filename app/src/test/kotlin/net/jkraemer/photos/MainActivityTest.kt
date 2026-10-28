package net.jkraemer.photos

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import java.io.File
import net.jkraemer.photos.immich.ConnectionStore
import net.jkraemer.photos.immich.ImmichConnection
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class MainActivityTest {
    @get:Rule val compose = createEmptyComposeRule()
    private val app get() = RuntimeEnvironment.getApplication() as PhotosApplication
    private var server: MockWebServer? = null

    @After fun stopServer() {
        server?.shutdown()
    }

    @Test fun `shows no title bar`() {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.onActivity { assertNull(it.actionBar) }
        }
    }

    @Test fun `declares the media location permission`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(Manifest.permission.ACCESS_MEDIA_LOCATION in info.requestedPermissions.orEmpty())
    }

    @Test fun `declares the internet permission the system geocoder demands`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_PERMISSIONS)
        assertTrue(Manifest.permission.INTERNET in info.requestedPermissions.orEmpty())
    }

    /** Launches with full media access and a fake Immich server, stored as the connection when [connected]. */
    private fun launch(connected: Boolean): ActivityScenario<MainActivity> {
        shadowOf(app).grantPermissions(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
        val immich = fakeImmichServer().also { server = it }
        if (connected) ConnectionStore(app.noBackupFilesDir).save(ImmichConnection(immich.serverUrl(), "test-key"))
        return ActivityScenario.launch(MainActivity::class.java)
    }

    private fun awaitText(text: String) = compose.waitUntil(10_000) {
        compose.onAllNodes(hasText(text)).fetchSemanticsNodes().isNotEmpty()
    }

    private val albumsFile get() = File(app.filesDir, "immich/albums.json")

    @Test fun `albums without a connection shows the form, and cancel returns to the library`() {
        launch(connected = false).use {
            compose.onNodeWithTag("section-albums").performClick()
            compose.onNodeWithText("Server URL").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.onNodeWithText("Server URL").assertDoesNotExist()
            compose.onNodeWithTag("section-library").assertIsSelected()
        }
    }

    @Test fun `a connection made in the form loads the albums at once`() {
        launch(connected = false).use {
            compose.onNodeWithTag("section-albums").performClick()
            compose.onNodeWithText("Server URL").performTextInput(server!!.serverUrl())
            compose.onNodeWithText("API key").performTextInput("test-key")
            compose.onNodeWithText("Connect").performClick()
            awaitText("Trip 2026")
            compose.onNodeWithText("Building Site").assertIsDisplayed()
        }
    }

    @Test fun `back from albums returns to the library`() {
        launch(connected = true).use { scenario ->
            compose.onNodeWithTag("section-albums").performClick()
            awaitText("Trip 2026")
            scenario.onActivity { it.onBackPressedDispatcher.onBackPressed() }
            compose.onNodeWithText("Trip 2026").assertDoesNotExist()
            compose.onNodeWithTag("section-library").assertIsSelected()
        }
    }

    @Test fun `disconnect clears the stored albums and the connection, and returns to the library`() {
        launch(connected = true).use {
            compose.onNodeWithTag("section-albums").performClick()
            awaitText("Trip 2026")
            compose.waitUntil(10_000) { albumsFile.exists() }
            compose.onNodeWithContentDescription("More").performClick()
            compose.onNodeWithText("Immich server…").performClick()
            compose.onNodeWithText("Disconnect").performClick()
            compose.waitUntil(10_000) { !albumsFile.exists() && ConnectionStore(app.noBackupFilesDir).load() == null }
            compose.onNodeWithTag("section-library").assertIsSelected()
            compose.onNodeWithText("Trip 2026").assertDoesNotExist()
        }
    }
}
