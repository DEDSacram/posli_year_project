package cz.bazar.android.util

import org.junit.Assert.assertEquals
import org.junit.Test

/** Datumy z API se zobrazují česky (d. M. yyyy) stejně jako na webu. */
class DatesTest {

    @Test
    fun `day formats ISO timestamp in czech style`() {
        assertEquals("5. 3. 2026", Dates.day("2026-03-05T14:07:00Z"))
        assertEquals("31. 12. 2025", Dates.day("2025-12-31T23:59:59+01:00"))
    }

    @Test
    fun `dateTime adds hours and minutes without leading zero on hour`() {
        assertEquals("5. 3. 2026 9:07", Dates.dateTime("2026-03-05T09:07:00Z"))
        assertEquals("5. 3. 2026 14:07", Dates.dateTime("2026-03-05T14:07:30.123Z"))
    }

    @Test
    fun `missing value shows fallback`() {
        assertEquals("—", Dates.day(null))
        assertEquals("—", Dates.day(""))
        assertEquals("—", Dates.dateTime("   "))
        assertEquals("neznámé", Dates.day(null, fallback = "neznámé"))
    }

    @Test
    fun `unparsable value is shown as is instead of crashing`() {
        assertEquals("2026-03-05", Dates.day("2026-03-05"))
        assertEquals("včera", Dates.dateTime("včera"))
    }
}