package net.jkraemer.photos

import net.jkraemer.photos.core.MediaId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SelectionTest {
    private val selection = Selection()
    private val a = MediaId.Local(1)
    private val b = MediaId.Local(2)

    @Test fun `it starts not selecting`() {
        assertNull(selection.selected.value)
    }

    @Test fun `start ticks one`() {
        selection.start(a)
        assertEquals(setOf(a), selection.selected.value)
    }

    @Test fun `toggle adds and removes`() {
        selection.start(a)
        selection.toggle(b)
        assertEquals(setOf(a, b), selection.selected.value)
        selection.toggle(a)
        assertEquals(setOf(b), selection.selected.value)
    }

    @Test fun `unticking the last ends selecting`() {
        selection.start(a)
        selection.toggle(a)
        assertNull(selection.selected.value)
    }

    @Test fun `keepOnly drops ids that are gone`() {
        selection.start(a)
        selection.toggle(b)
        selection.keepOnly(setOf(b, MediaId.Local(3)))
        assertEquals(setOf(b), selection.selected.value)
    }

    @Test fun `keepOnly with none of them left ends selecting`() {
        selection.start(a)
        selection.keepOnly(setOf(b))
        assertNull(selection.selected.value)
    }

    @Test fun `end ends selecting`() {
        selection.start(a)
        selection.end()
        assertNull(selection.selected.value)
    }
}
