package net.jkraemer.photos

import java.time.ZoneId
import java.util.TimeZone
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment

@RunWith(RobolectricTestRunner::class)
class PhotosApplicationTest {
    private val app get() = RuntimeEnvironment.getApplication() as PhotosApplication
    private val defaultZone = TimeZone.getDefault()

    @After fun restoreZone() {
        TimeZone.setDefault(defaultZone)
    }

    @Test fun `the zone follows a time zone change`() {
        TimeZone.setDefault(TimeZone.getTimeZone("Europe/Berlin"))
        assertEquals(ZoneId.of("Europe/Berlin"), app.zone.value)

        changeTimeZone(app, TimeZone.getTimeZone("Asia/Tokyo"))

        assertEquals(ZoneId.of("Asia/Tokyo"), app.zone.value)
    }
}
