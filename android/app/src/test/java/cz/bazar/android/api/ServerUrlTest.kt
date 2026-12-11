package cz.bazar.android.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Validace uživatelské adresy serveru: HTTPS povinně, HTTP jen debug/loopback. */
class ServerUrlTest {

    @Test
    fun httpsAcceptedAlways() {
        assertEquals("https://api.example.com", validateServerUrl("https://api.example.com/", false))
        assertEquals("https://192.168.1.5:8081", validateServerUrl("https://192.168.1.5:8081", false))
    }

    @Test
    fun httpPublicRejectedInRelease() {
        assertNull(validateServerUrl("http://evil.example.com", allowCleartext = false))
        assertNull(validateServerUrl("http://192.168.1.5:8081", allowCleartext = false))
    }

    @Test
    fun httpLoopbackAndEmulatorAllowedEvenInRelease() {
        assertEquals("http://10.0.2.2:8081", validateServerUrl("http://10.0.2.2:8081", allowCleartext = false))
        assertEquals("http://localhost:8081", validateServerUrl("http://localhost:8081/", allowCleartext = false))
        assertEquals("http://127.0.0.1:8081", validateServerUrl("http://127.0.0.1:8081", allowCleartext = false))
    }

    @Test
    fun httpAllowedAnywhereInDebug() {
        assertEquals("http://192.168.1.5:8081", validateServerUrl("http://192.168.1.5:8081", allowCleartext = true))
    }

    @Test
    fun garbageRejected() {
        assertNull(validateServerUrl("", allowCleartext = true))
        assertNull(validateServerUrl("   ", allowCleartext = true))
        assertNull(validateServerUrl("ftp://example.com", allowCleartext = true))
        assertNull(validateServerUrl("://bez-schematu", allowCleartext = true))
        assertNull(validateServerUrl(null, allowCleartext = true))
    }
}
