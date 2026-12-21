package cz.bazar.android.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * Typ souboru podle obsahu (magické bajty) — záloha, když galerie typ neuvede.
 * Server fotky i doklady ověřuje podle obsahu, takže špatný MIME by nahrání odmítl.
 */
class FilesTest {

    private fun bytes(vararg values: Int) = ByteArray(values.size) { values[it].toByte() }

    private fun ascii(text: String, padTo: Int = 0): ByteArray {
        val raw = text.toByteArray(Charsets.US_ASCII)
        return if (raw.size >= padTo) raw else raw + ByteArray(padTo - raw.size)
    }

    @Test
    fun `recognizes image formats`() {
        assertEquals("image/png", Files.sniffMime(bytes(0x89, 'P'.code, 'N'.code, 'G'.code, 0x0D, 0x0A)))
        assertEquals("image/jpeg", Files.sniffMime(bytes(0xFF, 0xD8, 0xFF, 0xE0)))
        assertEquals("image/gif", Files.sniffMime(ascii("GIF89a")))
        assertEquals("image/webp", Files.sniffMime(ascii("RIFF\u0000\u0000\u0000\u0000WEBPVP8 ")))
    }

    @Test
    fun `recognizes pdf for id documents`() {
        assertEquals("application/pdf", Files.sniffMime(ascii("%PDF-1.7")))
    }

    @Test
    fun `riff container that is not webp is unknown`() {
        assertNull(Files.sniffMime(ascii("RIFF\u0000\u0000\u0000\u0000WAVEfmt ")))
    }

    @Test
    fun `too short or unknown content is null`() {
        assertNull(Files.sniffMime(ByteArray(0)))
        assertNull(Files.sniffMime(bytes(0xFF, 0xD8)))
        assertNull(Files.sniffMime(ascii("hello world")))
    }
}