package com.achooluv.nikonlink.net

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class Wpa3PolicyTest {

    @Test
    fun `SAE scan result selects WPA3 on Android 10`() {
        assertEquals(
            true,
            Wpa3Policy.preference(29, listOf("[WPA3-SAE+WPA2-PSK-CCMP][ESS]")),
        )
    }

    @Test
    fun `non-SAE scan result selects WPA2`() {
        assertEquals(false, Wpa3Policy.preference(29, listOf("[WPA2-PSK-CCMP][ESS]")))
    }

    @Test
    fun `missing scan results stay unknown so the caller can retry`() {
        assertNull(Wpa3Policy.preference(29, null))
        assertNull(Wpa3Policy.preference(29, emptyList()))
    }

    @Test
    fun `below Android 10 WPA3 is unavailable`() {
        assertNull(Wpa3Policy.preference(28, listOf("[WPA3-SAE][ESS]")))
    }
}
