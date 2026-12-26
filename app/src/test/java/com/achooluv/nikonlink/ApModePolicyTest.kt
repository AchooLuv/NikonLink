package com.achooluv.nikonlink

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApModePolicyTest {

    @Test
    fun `AP host ignores the STA address and defaults to the camera hotspot address`() {
        assertEquals("192.168.1.1", apCameraHost(manualHost = null, rememberedApHost = ""))
        assertEquals("192.168.1.1", apCameraHost(manualHost = " ", rememberedApHost = null))
        assertEquals("10.0.0.1", apCameraHost(manualHost = null, rememberedApHost = " 10.0.0.1 "))
        assertEquals("192.168.0.1", apCameraHost(manualHost = " 192.168.0.1 ", rememberedApHost = "192.168.1.1"))
    }

    @Test
    fun `unknown SSID with connected Wi-Fi reuses the hotspot instead of requesting it`() {
        assertTrue(shouldReuseApWifi("Z502", "", null, connectedWifi = true, looksLikeCamera = false))
        assertTrue(shouldReuseApWifi("Z502", "", "<unknown ssid>", connectedWifi = true, looksLikeCamera = false))
        assertTrue(shouldReuseApWifi(null, "Z502", null, connectedWifi = true, looksLikeCamera = false))
    }

    @Test
    fun `a known different SSID requests the camera network`() {
        assertFalse(shouldReuseApWifi("Z502", "", "ChinaNet-FA1E_5G", connectedWifi = true, looksLikeCamera = false))
        assertFalse(shouldReuseApWifi("Z502", "", null, connectedWifi = false, looksLikeCamera = false))
    }

    @Test
    fun `matching or obvious camera SSIDs reuse current Wi-Fi`() {
        assertTrue(shouldReuseApWifi("Z502", "", "z502", connectedWifi = true, looksLikeCamera = false))
        assertTrue(shouldReuseApWifi(null, "Z502", "Z502", connectedWifi = true, looksLikeCamera = false))
        assertTrue(shouldReuseApWifi(null, "Z502", "NIKON_JJJJ_21445", connectedWifi = true, looksLikeCamera = true))
    }

    @Test
    fun `no target SSID keeps the current Wi-Fi`() {
        assertTrue(shouldReuseApWifi(null, "", "home", connectedWifi = true, looksLikeCamera = false))
        assertTrue(shouldReuseApWifi(null, "", null, connectedWifi = false, looksLikeCamera = false))
    }
}
