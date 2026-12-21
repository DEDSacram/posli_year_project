package cz.bazar.android.util

import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException

/**
 * Čas zprávy pro chat: dnes jen „14:05“, letos „21. 12. 14:05“, starší i s rokem.
 * Server posílá `sentAt` jako ISO-8601 s posunem (např. `2026-12-21T13:05:00+01:00`).
 */
object ChatTime {

    private val TIME = DateTimeFormatter.ofPattern("H:mm")
    private val DAY_TIME = DateTimeFormatter.ofPattern("d. M. H:mm")
    private val FULL = DateTimeFormatter.ofPattern("d. M. yyyy")

    /** Prázdný text, když čas chybí nebo ho nejde přečíst — chat se kvůli tomu nerozbije. */
    fun format(
        sentAt: String,
        zone: ZoneId = ZoneId.systemDefault(),
        today: LocalDate = LocalDate.now(zone),
    ): String {
        if (sentAt.isBlank()) return ""
        val local = try {
            OffsetDateTime.parse(sentAt).atZoneSameInstant(zone)
        } catch (e: DateTimeParseException) {
            return ""
        }
        return when {
            local.toLocalDate() == today -> local.format(TIME)
            local.year == today.year -> local.format(DAY_TIME)
            else -> local.format(FULL)
        }
    }
}