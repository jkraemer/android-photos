package net.jkraemer.photos.core

import org.junit.Assert.assertEquals
import org.junit.Test

class ControlsFadeTest {
    @Test fun `text well below the controls is fully opaque`() =
        assertEquals(1f, alphaUnderControls(textTop = 300f, controlsBottom = 100f, fadeDistance = 50f), 0f)

    @Test fun `text fades linearly over the distance above it`() =
        assertEquals(0.4f, alphaUnderControls(textTop = 120f, controlsBottom = 100f, fadeDistance = 50f), 0.0001f)

    @Test fun `text that reaches the controls is gone`() {
        assertEquals(0f, alphaUnderControls(textTop = 100f, controlsBottom = 100f, fadeDistance = 50f), 0f)
        assertEquals(0f, alphaUnderControls(textTop = -40f, controlsBottom = 100f, fadeDistance = 50f), 0f)
    }
}
