package ru.rainedev.sirinmusic

import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.net.ConnectException

class UserFacingErrorTest : LocalizedTest() {
    @Test fun rawConnectFailuresBecomeALocalizedServerMessage() {
        val error = IOException("Failed to connect to /192.168.31.181:8787")
        assertTrue(error.isConnectionFailure())
        assertEquals("Нет связи с сервером", error.userMessage())
        assertTrue("Failed to connect to /192.168.31.181:8787".isRawConnectionMessage())
    }

    @Test fun nestedConnectExceptionIsTreatedAsUnreachableServer() {
        val error = RuntimeException("wrapper", ConnectException("Connection refused"))
        assertTrue(error.isConnectionFailure())
        assertEquals("Нет связи с сервером", error.userMessage())
    }

    @Test fun ordinaryFailuresKeepTheirOwnText() {
        val error = IllegalStateException("Refresh failed")
        assertFalse(error.isConnectionFailure())
        assertEquals("Refresh failed", error.userMessage())
    }
}
