package com.achooluv.nikonlink

import com.achooluv.nikonlink.camera.CameraFile
import com.achooluv.nikonlink.ptp.Ptp
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadOutcomeTest {

    private fun file(handle: Int, size: Long = 100) = CameraFile(
        handle = handle,
        name = "DSC_$handle.JPG",
        format = Ptp.FORMAT_JPEG,
        size = size,
        captureTime = null,
    )

    @Test
    fun `successful retry clears the previous failure`() {
        val a = file(1)
        val b = file(2)
        assertEquals(emptyList<CameraFile>(), mergeDownloadFailures(listOf(a, b), listOf(a, b), emptyList()))
    }

    @Test
    fun `partial success keeps only the files that failed`() {
        val a = file(1)
        val b = file(2)
        assertEquals(listOf(b), mergeDownloadFailures(listOf(a, b), listOf(a, b), listOf(b)))
    }

    @Test
    fun `new successful batch leaves unrelated previous failures alone`() {
        val a = file(1)
        val b = file(2)
        assertEquals(listOf(a), mergeDownloadFailures(listOf(a), listOf(b), emptyList()))
    }

    @Test
    fun `failures are not duplicated`() {
        val a = file(1)
        assertEquals(listOf(a), mergeDownloadFailures(listOf(a), listOf(a), listOf(a)))
    }
}
