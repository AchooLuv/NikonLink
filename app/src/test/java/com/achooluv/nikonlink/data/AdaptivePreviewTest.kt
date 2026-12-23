package com.achooluv.nikonlink.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Automatic live-view preset selection from frame timings. */
class AdaptivePreviewTest {

    @Test
    fun `fast link climbs from VGA to XGA Fine in two stable steps`() {
        val c = AdaptivePreviewController(initialLevel = 0)
        // 3 s of quick small frames unlocks 标准.
        assertEquals(0, c.onFrame(60, 18_000, 0))
        assertEquals(0, c.onFrame(60, 18_000, 2_999))
        assertEquals(1, c.onFrame(60, 18_000, 3_000))
        // 6 s at 标准 unlocks 高画质.
        assertEquals(1, c.onFrame(90, 70_000, 4_000))
        assertEquals(1, c.onFrame(90, 70_000, 9_999))
        assertEquals(2, c.onFrame(90, 70_000, 10_000))
        // Already at the top level: nothing left to upgrade.
        assertEquals(2, c.onFrame(90, 70_000, 20_000))
    }

    @Test
    fun `a single hiccup restarts the upgrade hold`() {
        val c = AdaptivePreviewController(initialLevel = 0)
        c.onFrame(60, 18_000, 0)
        c.onFrame(60, 18_000, 2_000)
        // Too slow for comfort: hold restarts.
        c.onFrame(200, 18_000, 2_500)
        assertEquals(0, c.onFrame(60, 18_000, 5_000))
        assertEquals(0, c.onFrame(60, 18_000, 7_999))
        assertEquals(1, c.onFrame(60, 18_000, 8_000))
    }

    @Test
    fun `two slow frames drop one level quickly`() {
        val c = AdaptivePreviewController(initialLevel = 2)
        assertEquals(2, c.onFrame(150, 110_000, 0))
        assertEquals(2, c.onFrame(330, 110_000, 1_000))
        assertEquals(1, c.onFrame(330, 110_000, 2_000))
        // 标准 has a looser ceiling; two 550 ms frames push it to 流畅.
        assertEquals(1, c.onFrame(550, 110_000, 3_000))
        assertEquals(0, c.onFrame(550, 110_000, 4_000))
        assertEquals(0, c.onFrame(550, 110_000, 5_000))
    }

    @Test
    fun `oversized frames count as slow even when fast to fetch`() {
        val c = AdaptivePreviewController(initialLevel = 2)
        c.onFrame(10, 210_000, 0)
        assertEquals(1, c.onFrame(10, 210_000, 100))
    }

    @Test
    fun `starting level is clamped to the supported range`() {
        assertEquals(0, AdaptivePreviewController(initialLevel = -5).level)
        assertEquals(2, AdaptivePreviewController(initialLevel = 99).level)
    }
}
