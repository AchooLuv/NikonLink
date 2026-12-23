package com.achooluv.nikonlink.data

import org.junit.Assert.assertEquals
import org.junit.Test

/** Share-JPEG sizing and naming helpers for the compressed download mode. */
class TransferQualityTest {

    @Test
    fun `share size fits the long edge and preserves aspect ratio`() {
        assertEquals(1920 to 1277, fitWithin(6048, 4024))
        assertEquals(1277 to 1920, fitWithin(4024, 6048))
        assertEquals(1920 to 1920, fitWithin(4000, 4000))
    }

    @Test
    fun `share size never upscales small sources`() {
        assertEquals(1600 to 1200, fitWithin(1600, 1200))
        assertEquals(640 to 480, fitWithin(640, 480))
    }

    @Test
    fun `raw share copies use the matching jpg name`() {
        assertEquals("DSC_0001.JPG", shareJpegName("DSC_0001.NEF", isRaw = true))
        assertEquals("DSC_0001.JPG", shareJpegName("DSC_0001.JPG", isRaw = false))
        assertEquals("VIDEO.JPG", shareJpegName("VIDEO", isRaw = true))
    }

    @Test
    fun `quality parses stored keys and defaults to original`() {
        assertEquals(TransferQuality.ORIGINAL, TransferQuality.from(null))
        assertEquals(TransferQuality.COMPRESSED, TransferQuality.from("compressed"))
        assertEquals(TransferQuality.ORIGINAL, TransferQuality.from("garbage"))
    }
}
