package cz.bazar.android.util

/**
 * Kontrola vstupů před odesláním do API — stejná pravidla jako na webu
 * (`frontend/src/components/validation.ts`), aby se chyby hlásily hned
 * a bez zbytečného síťového požadavku. Čisté funkce → snadno testovatelné.
 */
object Validate {

    /** Chybová hláška, nebo prázdný řetězec, když je hodnota v pořádku. */
    fun email(value: String): String {
        val v = value.trim()
        return if (EMAIL.matches(v)) "" else "Zadejte platný e-mail (např. jan.novak@email.cz)."
    }

    fun password(value: String): String =
        if (value.length >= 8) "" else "Heslo musí mít aspoň 8 znaků."

    fun displayName(value: String): String {
        val v = value.trim()
        return when {
            v.isEmpty() -> "Zobrazované jméno je povinné."
            v.length < 2 -> "Jméno je příliš krátké."
            else -> ""
        }
    }

    /** Jméno a příjmení — stejné pravidlo jako web `vPersonName`. */
    fun personName(label: String, value: String): String {
        val v = value.trim()
        return when {
            v.isEmpty() -> "$label je povinné."
            v.length < 2 -> "$label je příliš krátké."
            !PERSON_NAME.matches(v) -> "$label smí obsahovat jen písmena, mezery a pomlčky."
            else -> ""
        }
    }

    fun title(value: String): String {
        val v = value.trim()
        return when {
            v.isEmpty() -> "Název je povinné."
            v.length < 3 -> "Název musí mít aspoň 3 znaky."
            else -> ""
        }
    }

    fun description(value: String): String {
        val v = value.trim()
        return when {
            v.isEmpty() -> "Popis je povinný."
            v.length < 10 -> "Popis musí mít aspoň 10 znaků."
            else -> ""
        }
    }

    fun price(value: String): String {
        val raw = value.trim()
        if (raw.isEmpty()) return "Cena je povinná."
        if (raw.startsWith("-")) return "Cena musí být alespoň 0,01 Kč."
        val parsed = Czk.parse(raw)
            ?: return "Cena musí být číslo s nejvýš 2 desetinnými místy (např. 1999,90)."
        if (parsed < Czk.MIN) return "Cena musí být alespoň 0,01 Kč."
        if (parsed > Czk.MAX) return "Cena může být nejvýš 100 000 000 Kč."
        return ""
    }

    /** Volitelná cena (filtr vyhledávání): prázdná hodnota je platná. */
    fun optionalPrice(value: String): String =
        if (value.isBlank()) "" else price(value)

    /** Kategorie / stav musí být vybrané (první položka spinneru je prázdná). */
    fun requiredChoice(label: String, value: String): String =
        if (value.isBlank()) "$label je povinné." else ""

    fun city(value: String): String =
        if (value.trim().length < 2) "Zadejte město." else ""

    /** PSČ ve tvaru 12345 nebo 123 45. */
    fun postalCode(value: String): String {
        val v = value.trim()
        return when {
            v.isEmpty() -> "PSČ je povinné."
            POSTAL.matches(v) -> ""
            else -> "PSČ má tvar 110 00."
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

    fun iban(value: String): String {
        val c = ibanCompact(value)
        if (c.isEmpty()) return "IBAN je povinný."
        if (c.startsWith("CZ") && !Regex("^CZ\\d{22}$").matches(c)) {
            return "Český IBAN má tvar CZ + 22 číslic (celkem 24 znaků)."
        }
        if (!IBAN_FORMAT.matches(c)) return "IBAN má špatný formát (2 písmena, 2 číslice, pak 11–30 znaků)."
        if (!ibanValid(c)) return "IBAN neprošel kontrolním součtem."
        return ""
    }

    /** Datum narození: formát RRRR-MM-DD a věk alespoň 15 let (stejné pravidlo jako web i backend). */
    fun dateOfBirth(value: String): String {
        val v = value.trim()
        if (v.isEmpty()) return "Datum narození je povinné."
        val dob = try {
            java.time.LocalDate.parse(v)
        } catch (e: Exception) {
            return "Datum ve tvaru RRRR-MM-DD (např. 1990-05-05)."
        }
        val today = java.time.LocalDate.now()
        if (!dob.isBefore(today)) return "Datum narození musí být v minulosti."
        if (dob.isAfter(today.minusYears(15))) return "Musí vám být alespoň 15 let."
        return ""
    }

    private val EMAIL = Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]{2,}$")
    private val PERSON_NAME = Regex("^[A-Za-zÁČĎÉĚÍŇÓŘŠŤÚŮÝŽáčďéěíňóřšťúůýž'’\\- ]+$")
    private val POSTAL = Regex("^\\d{3} ?\\d{2}$")
    private val IBAN_FORMAT = Regex("^[A-Z]{2}\\d{2}[A-Z0-9]{11,30}$")
}