package net.jkraemer.photos.immich

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class ConnectionStoreTest {
    @get:Rule val folder = TemporaryFolder()
    private val connection = ImmichConnection("https://immich.example.org", "secret-key")

    @Test fun savedConnectionLoadsAgain() {
        val store = ConnectionStore(folder.root)
        assertNull(store.load())
        store.save(connection)
        assertEquals(connection, ConnectionStore(folder.root).load())
    }

    @Test fun clearForgetsTheConnection() {
        val store = ConnectionStore(folder.root)
        store.save(connection)
        store.clear()
        assertNull(store.load())
    }

    @Test fun connectionTextHidesTheKey() {
        assertEquals("ImmichConnection(serverUrl=https://immich.example.org, apiKey=***)", connection.toString())
    }

    @Test fun fileLivesInTheGivenDirectory() {
        ConnectionStore(folder.root).save(connection)
        assertTrue(File(folder.root, "immich-connection.json").isFile)
    }
}
