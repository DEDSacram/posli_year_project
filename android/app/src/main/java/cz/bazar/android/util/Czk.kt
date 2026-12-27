package cz.bazar.android.util

import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Locale

/**
 * Ceny v Kč s haléři — stejná pravidla jako backend a web:
 * rozsah 0,01–100 000 000 Kč, nejvýš 2 desetinná místa, bez tichého zaokrouhlení.
 */
object Czk {

    val MIN: BigDecimal = BigDecimal("0.01")
    val MAX: BigDecimal = BigDecimal("100000000.00")

    private val INPUT = Regex("^\\d+(?:\\.\\d{1,2})?$")

    /**
     * Převede uživatelský zápis (čárka i tečka, mezery v tisících) na kanonický
     * tvar s tečkou a 2 desetinnými místy. Vrací `null` pro neplatný tvar.
     */
    fun normalize(raw: String?): String? {
        val s = raw.orEmpty()
            .trim()
            .replace(Regex("[\\s\\u00A0\\u202F]"), "")
            .replace(',', '.')
        if (!INPUT.matches(s)) return null
        return try {
            BigDecimal(s).setScale(2, RoundingMode.UNNECESSARY).toPlainString()
        } catch (_: ArithmeticException) {
            null
        }
    }

    /** Cena z uživatelského vstupu jako [BigDecimal], nebo `null` při neplatném tvaru. */
    fun parse(raw: String?): BigDecimal? = normalize(raw)?.let { BigDecimal(it) }

    /** Je hodnota v povoleném rozsahu 0,01–100 000 000 Kč? */
    fun inRange(value: BigDecimal): Boolean =
        value >= MIN && value <= MAX

    /** Text pro předvyplnění formuláře (tečka, vždy 2 desetinná místa). */
    fun formatInput(value: BigDecimal?): String =
        value?.setScale(2, RoundingMode.HALF_UP)?.toPlainString().orEmpty()

    /** Zobrazení částky s 2 desetinnými místy a českým oddělovačem tisíců, např. `1 999,90 Kč`. */
    fun format(value: BigDecimal?): String {
        val amount = (value ?: BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
        val symbols = DecimalFormatSymbols(Locale.forLanguageTag("cs-CZ"))
        val format = DecimalFormat("#,##0.00", symbols)
        return format.format(amount) + " Kč"
    }
}
