package com.achooluv.nikonlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NikonModeLabelTest {

    @Test
    fun `Nikon exposure mode values map to the right labels`() {
        assertEquals("M", nikonModeLabel(1))
        assertEquals("P", nikonModeLabel(2))
        assertEquals("A", nikonModeLabel(3))
        assertEquals("S", nikonModeLabel(4))
        assertEquals("AUTO", nikonModeLabel(32784))
        assertEquals("AUTO无闪", nikonModeLabel(32792))
        assertEquals("U1", nikonModeLabel(32848))
        assertEquals("U2", nikonModeLabel(32849))
        assertEquals("U3", nikonModeLabel(32850))
    }

    @Test
    fun `auto is kept in the selectable mode values`() {
        assertTrue(32784 in NIKON_MODE_VALUES)
        assertTrue(32792 in NIKON_MODE_VALUES)
        assertTrue(2 in NIKON_MODE_VALUES)
    }

    @Test
    fun `unknown mode values are still labelled`() {
        assertEquals("模式 5", nikonModeLabel(5))
    }
}
