package cz.bazar.android.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.math.BigDecimal

/** Ceny v Kč s haléři — stejná pravidla jako backend a web. */
class CzkTest {

    @Test
    fun `normalize accepts comma, dot and thousands spaces`() {
        assertEquals("1999.90", Czk.normalize("1999,9"))
        assertEquals("1999.90", Czk.normalize("1 999,90"))
        assertEquals("1999.90", Czk.normalize("1999.90"))
        assertEquals("100.00", Czk.normalize("100"))
        assertEquals("0.01", Czk.normalize("0,01"))
    }

    @Test
    fun `normalize rejects more than two decimals and invalid input`() {
        assertNull(Czk.normalize("1.234"))
        assertNull(Czk.normalize("1,230"))
        assertNull(Czk.normalize("-5"))
        assertNull(Czk.normalize("abc"))
        assertNull(Czk.normalize(""))
        assertNull(Czk.normalize(null))
    }

    @Test
    fun `range honors backend limits`() {
        assertTrue(Czk.inRange(BigDecimal("0.01")))
        assertTrue(Czk.inRange(BigDecimal("100000000.00")))
        assertFalse(Czk.inRange(BigDecimal("0.00")))
        assertFalse(Czk.inRange(BigDecimal("100000000.01")))
    }

    @Test
    fun `formatInput uses dot and always two decimals`() {
        assertEquals("1999.90", Czk.formatInput(BigDecimal("1999.9")))
        assertEquals("1500.00", Czk.formatInput(BigDecimal("1500")))
        assertEquals("", Czk.formatInput(null))
    }

    @Test
    fun `format shows integer without decimals and otherwise two decimals`() {
        fun normalize(s: String): String = s.replace('\u00A0', ' ').replace('\u202F', ' ')
        assertEquals("1 500 Kč", normalize(Czk.format(BigDecimal("1500"))))
        assertEquals("0 Kč", normalize(Czk.format(null)))
        assertEquals("0 Kč", normalize(Czk.format(BigDecimal("0"))))
        assertEquals("1 999,90 Kč", normalize(Czk.format(BigDecimal("1999.9"))))
        assertEquals("0,50 Kč", normalize(Czk.format(BigDecimal("0.5"))))
        assertEquals("0,01 Kč", normalize(Czk.format(BigDecimal("0.01"))))
        assertEquals("0,05 Kč", normalize(Czk.format(BigDecimal("0.05"))))
        assertEquals("1 999,95 Kč", normalize(Czk.format(BigDecimal("1999.95"))))
    }
}
