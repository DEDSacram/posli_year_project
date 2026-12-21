package cz.bazar.android.util

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/** Formát času zprávy v chatu (podle dne odeslání, v časové zóně telefonu). */
class ChatTimeTest {

    private val prague = ZoneId.of("Europe/Prague")
    private val today = LocalDate.of(2026, 12, 21)

    @Test
    fun `today shows only time`() {
        assertEquals("13:05", ChatTime.format("2026-12-21T13:05:00+01:00", prague, today))
    }

    @Test
    fun `utc time is converted to local zone`() {
        assertEquals("13:05", ChatTime.format("2026-12-21T12:05:00Z", prague, today))
        // 23:30 UTC je v Praze už další den.
        assertEquals("22. 12. 0:30", ChatTime.format("2026-12-21T23:30:00Z", prague, today))
    }

    @Test
    fun `earlier this year shows day and time`() {
        assertEquals("3. 6. 9:15", ChatTime.format("2026-06-03T09:15:00+02:00", prague, today))
    }

    @Test
    fun `previous year shows full date`() {
        assertEquals("31. 12. 2025", ChatTime.format("2025-12-31T10:00:00+01:00", prague, today))
    }

    @Test
    fun `missing or invalid time is empty`() {
        assertEquals("", ChatTime.format("", prague, today))
        assertEquals("", ChatTime.format("včera", prague, today))
    }
}