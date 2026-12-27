package cz.bazar.android.util

import java.time.OffsetDateTime
import java.time.format.DateTimeFormatter

/** Formátování datumů z API (ISO-8601 s `Z`/posunem) jako na webu (`fmtDate` / `fmtDateDay`). */
object Dates {
    private val DAY = DateTimeFormatter.ofPattern("d. M. yyyy")
    private val DATE_TIME = DateTimeFormatter.ofPattern("d. M. yyyy H:mm")

    private fun parse(iso: String?): OffsetDateTime? {
        if (iso.isNullOrBlank()) return null
        return try {
            OffsetDateTime.parse(iso)
        } catch (_: Exception) {
            null
        }
    }

    fun day(iso: String?, fallback: String = "—"): String =
        parse(iso)?.format(DAY) ?: iso?.takeIf { it.isNotBlank() } ?: fallback

    fun dateTime(iso: String?, fallback: String = "—"): String =
        parse(iso)?.format(DATE_TIME) ?: iso?.takeIf { it.isNotBlank() } ?: fallback
}
