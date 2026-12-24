package com.achooluv.nikonlink.ptp

import org.junit.Assert.assertEquals
import org.junit.Test

class PtpConstantsTest {

    @Test
    fun `EndLiveView uses the documented Nikon opcode`() {
        assertEquals(0x9202, Ptp.OP_NIKON_END_LIVE_VIEW)
    }
}
