package cz.bazar.android.util

import android.content.Context
import androidx.annotation.StringRes
import cz.bazar.android.R

/**
 * Kontrola vstupů před odesláním do API — stejná pravidla jako na webu
 * (`frontend/src/components/validation.ts`), aby se chyby hlásily hned
 * a bez zbytečného síťového požadavku. Čisté funkce → snadno testovatelné.
 *
 * Každá kontrola vrací `null`, když je hodnota v pořádku, jinak [Problem] —
 * odkaz na hlášku ve `strings.xml`, kterou obrazovka přeloží přes [Problem.text].
 * Díky tomu Validate nepotřebuje Context a testy běží na čistém JVM.
 */
object Validate {

    /** Chyba kontroly: hláška ze `strings.xml`, případně s názvem pole (např. „Jméno je povinné.“). */
    data class Problem(@StringRes val message: Int, @StringRes val field: Int? = null) {
        fun text(ctx: Context): String =
            if (field == null) ctx.getString(message) else ctx.getString(message, ctx.getString(field))
    }

    fun email(value: String): Problem? {
        val v = value.trim()
        return if (EMAIL.matches(v)) null else Problem(R.string.err_email)
    }

    fun password(value: String): Problem? =
        if (value.length >= 8) null else Problem(R.string.err_password)

    fun displayName(value: String): Problem? {
        val v = value.trim()
        return when {
            v.isEmpty() -> Problem(R.string.err_display_name_required)
            v.length < 2 -> Problem(R.string.err_display_name_short)
            else -> null
        }
    }

    /** Jméno a příjmení — stejné pravidlo jako web `vPersonName`. */
    fun personName(@StringRes label: Int, value: String): Problem? {
        val v = value.trim()
        return when {
            v.isEmpty() -> Problem(R.string.err_field_required, label)
            v.length < 2 -> Problem(R.string.err_field_short, label)
            !PERSON_NAME.matches(v) -> Problem(R.string.err_person_name_chars, label)
            else -> null
        }
    }

    fun title(value: String): Problem? {
        val v = value.trim()
        return when {
            v.isEmpty() -> Problem(R.string.err_title_required)
            v.length < 3 -> Problem(R.string.err_title_short)
            else -> null
        }
    }

    fun description(value: String): Problem? {
        val v = value.trim()
        return when {
            v.isEmpty() -> Problem(R.string.err_description_required)
            v.length < 10 -> Problem(R.string.err_description_short)
            else -> null
        }
    }

    fun price(value: String): Problem? {
        val raw = value.trim()
        if (raw.isEmpty()) return Problem(R.string.err_price_required)
        if (raw.startsWith("-")) return Problem(R.string.err_price_min)
        val parsed = Czk.parse(raw) ?: return Problem(R.string.err_price_format)
        if (parsed < Czk.MIN) return Problem(R.string.err_price_min)
        if (parsed > Czk.MAX) return Problem(R.string.err_price_max)
        return null
    }

    /** Volitelná cena (filtr vyhledávání): prázdná hodnota je platná. */
    fun optionalPrice(value: String): Problem? =
        if (value.isBlank()) null else price(value)

    /** Kategorie / stav musí být vybrané (první položka spinneru je prázdná). */
    fun requiredChoice(@StringRes label: Int, value: String): Problem? =
        if (value.isBlank()) Problem(R.string.err_field_required, label) else null

    fun city(value: String): Problem? =
        if (value.trim().length < 2) Problem(R.string.err_city) else null

    /** PSČ ve tvaru 12345 nebo 123 45. */
    fun postalCode(value: String): Problem? {
        val v = value.trim()
        return when {
            v.isEmpty() -> Problem(R.string.err_zip_required)
            POSTAL.matches(v) -> null
            else -> Problem(R.string.err_zip_format)
        }
    }

    /** IBAN bez mezer a pomlček, velkými písmeny. */
    fun ibanCompact(value: String): String =
        value.replace(Regex("[\\s-]"), "").uppercase()

    /** Kontrolní součet mod-97 podle normy ISO 13616. */
    fun ibanValid(value: String): Boolean {
        val v = ibanCompact(value)
        if (!IBAN_FORMAT.matches(v)) return false
        val rearranged = v.substring(4) + v.substring(0, 4)
        val digits = StringBuilder()
        for (c in rearranged) {
            digits.append(if (c.isLetter()) (c.code - 'A'.code + 10).toString() else c.toString())
        }
        var rem = 0L
        for (ch in digits) {
            rem = (rem * 10 + (ch - '0')) % 97
        }
        return rem == 1L
    }

    fun iban(value: String): Problem? {
        val c = ibanCompact(value)
        if (c.isEmpty()) return Problem(R.string.err_iban_required)
        if (c.startsWith("CZ") && !Regex("^CZ\\d{22}$").matches(c)) {
            return Problem(R.string.err_iban_cz_format)
        }
        if (!IBAN_FORMAT.matches(c)) return Problem(R.string.err_iban_format)
        if (!ibanValid(c)) return Problem(R.string.err_iban_checksum)
        return null
    }

    /** Datum narození: formát RRRR-MM-DD a věk alespoň 15 let (stejné pravidlo jako web i backend). */
    fun dateOfBirth(value: String): Problem? {
        val v = value.trim()
        if (v.isEmpty()) return Problem(R.string.err_dob_required)
        val dob = try {
            java.time.LocalDate.parse(v)
        } catch (e: Exception) {
            return Problem(R.string.err_dob_format)
        }
        val today = java.time.LocalDate.now()
        if (!dob.isBefore(today)) return Problem(R.string.err_dob_future)
        if (dob.isAfter(today.minusYears(15))) return Problem(R.string.err_dob_age)
        return null
    }

    private val EMAIL = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$")
    private val PERSON_NAME = Regex("^[A-Za-zÁČĎÉĚÍŇÓŘŠŤÚŮÝŽáčďéěíňóřšťúůýž'’\\- ]+$")
    private val POSTAL = Regex("^\\d{3} ?\\d{2}$")
    private val IBAN_FORMAT = Regex("^[A-Z]{2}\\d{2}[A-Z0-9]{11,30}$")
}