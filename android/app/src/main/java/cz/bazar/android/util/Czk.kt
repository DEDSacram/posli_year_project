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

    /**
     * Zobrazení částky s českým oddělovačem tisíců: celé číslo bez desetinné části
     * (`1 500 Kč`), jinak vždy 2 desetinná místa (`1 999,90 Kč`, `0,50 Kč`).
     */
    fun format(value: BigDecimal?): String {
        val amount = (value ?: BigDecimal.ZERO).setScale(2, RoundingMode.HALF_UP)
        val symbols = DecimalFormatSymbols(Locale.forLanguageTag("cs-CZ"))
        val pattern = if (amount.remainder(BigDecimal.ONE).compareTo(BigDecimal.ZERO) == 0) {
            "#,##0"
        } else {
            "#,##0.00"
        }
        return DecimalFormat(pattern, symbols).format(amount) + " Kč"
    }
}
