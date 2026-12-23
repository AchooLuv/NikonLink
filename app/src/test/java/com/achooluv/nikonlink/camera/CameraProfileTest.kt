package com.achooluv.nikonlink.camera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Model-name normalisation and per-generation capability decisions. */
class CameraProfileTest {

    @Test
    fun `Z 6II is recognised in all spellings the body reports`() {
        for (raw in listOf("Z 6_2", "Z6_2", "Z 6II", "Z6II", "NIKON Z 6_2", " z 6_2 ")) {
            val profile = CameraProfile.forModel(raw)
            assertEquals("generation for '$raw'", CameraGeneration.GEN2, profile.generation)
            assertEquals("display name for '$raw'", "Z6II", profile.displayName)
            assertFalse("gen 2 has no PTP pairing ops ('$raw')", profile.supportsPtpPairing)
            assertTrue("EXPEED 6 is sensitive to bare probes ('$raw')", profile.sensitiveToBareProbe)
            assertTrue(profile.supportsPartialObject)
            assertTrue(profile.supportsLargeThumb)
        }
    }

    @Test
    fun `generation detection does not confuse similar tokens`() {
        val expected = mapOf(
            "Z 5" to (CameraGeneration.GEN1 to "Z5"),
            "Z 5_2" to (CameraGeneration.GEN3 to "Z5II"),
            "Z5II" to (CameraGeneration.GEN3 to "Z5II"),
            "Z 50" to (CameraGeneration.GEN1 to "Z50"),
            "Z 50_2" to (CameraGeneration.GEN3 to "Z50II"),
            "Z50II" to (CameraGeneration.GEN3 to "Z50II"),
            "Z 6" to (CameraGeneration.GEN1 to "Z6"),
            "Z 6_3" to (CameraGeneration.GEN3 to "Z6III"),
            "Z6III" to (CameraGeneration.GEN3 to "Z6III"),
            "Z 7" to (CameraGeneration.GEN1 to "Z7"),
            "Z 7_2" to (CameraGeneration.GEN2 to "Z7II"),
            "Z 30" to (CameraGeneration.GEN2 to "Z30"),
            "Z fc" to (CameraGeneration.GEN2 to "Zfc"),
            "Z f" to (CameraGeneration.GEN3 to "Zf"),
            "Z 8" to (CameraGeneration.GEN3 to "Z8"),
            "Z 9" to (CameraGeneration.GEN3 to "Z9"),
            "ZR" to (CameraGeneration.GEN3 to "ZR"),
        )
        for ((raw, want) in expected) {
            val profile = CameraProfile.forModel(raw)
            assertEquals("generation for '$raw'", want.first, profile.generation)
            assertEquals("display name for '$raw'", want.second, profile.displayName)
        }
    }

    @Test
    fun `gen 3 bodies keep PTP pairing and gen 1 and 2 never use it`() {
        assertTrue(CameraProfile.forModel("Z 50II").supportsPtpPairing)
        assertTrue(CameraProfile.forModel("Z 8").supportsPtpPairing)
        assertFalse(CameraProfile.forModel("Z 6_2").supportsPtpPairing)
        assertFalse(CameraProfile.forModel("Z 30").supportsPtpPairing)
        assertFalse(CameraProfile.forModel("Z 6").supportsPtpPairing)
        assertTrue(CameraProfile.forModel("Z 6_2").sensitiveToBareProbe)
        assertTrue(CameraProfile.forModel("Z 6").sensitiveToBareProbe)
        assertFalse(CameraProfile.forModel("Z 6III").sensitiveToBareProbe)
    }

    @Test
    fun `unknown body keeps modern defaults`() {
        val profile = CameraProfile.forModel("NIKON D780")
        assertEquals(CameraGeneration.UNKNOWN, profile.generation)
        assertEquals("", profile.displayName)
        assertTrue(profile.supportsPtpPairing)
        assertTrue(profile.supportsLargeThumb)
        assertFalse(profile.sensitiveToBareProbe)
    }
}
