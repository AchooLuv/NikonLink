package com.achooluv.nikonlink.cloud

import org.junit.Assert.assertEquals
import org.junit.Test
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class CloudErrorMessageTest {

    @Test
    fun `offline network failures get the camera-wifi guidance`() {
        assertEquals(CLOUD_OFFLINE_MESSAGE, cloudErrorMessage(UnknownHostException("api.example")))
        assertEquals(CLOUD_OFFLINE_MESSAGE, cloudErrorMessage(SocketTimeoutException("timeout")))
    }

    @Test
    fun `maintenance and bad responses use their own short messages`() {
        assertEquals(CLOUD_UNAVAILABLE_MESSAGE, cloudErrorMessage(CloudServiceException(CLOUD_UNAVAILABLE_MESSAGE)))
        assertEquals(CLOUD_BAD_RESPONSE_MESSAGE, cloudErrorMessage(CloudServiceException(CLOUD_BAD_RESPONSE_MESSAGE)))
    }

    @Test
    fun `unexpected failures never leak raw exceptions`() {
        assertEquals(CLOUD_UNKNOWN_MESSAGE, cloudErrorMessage(IllegalStateException("secret raw details")))
    }
}
