package cz.bazar.android.util

import cz.bazar.android.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Validace vstupů před odesláním do API — musí souhlasit s pravidly backendu. */
class ValidateTest {

    @Test
    fun `email accepts valid addresses`() {
        assertNull(Validate.email("jan.novak@email.cz"))
        assertNull(Validate.email("  a@b.co  "))
    }

    @Test
    fun `email rejects malformed addresses`() {
        assertNotNull(Validate.email(""))
        assertNotNull(Validate.email("jan@"))
        assertNotNull(Validate.email("jan@email"))
        assertNotNull(Validate.email("jan email@email.cz"))
    }

    @Test
    fun `password requires eight characters`() {
        assertNotNull(Validate.password("kratke"))
        assertNull(Validate.password("dlouheheslo"))
    }

    @Test
    fun `displayName requires at least two characters`() {
        assertNotNull(Validate.displayName(""))
        assertNotNull(Validate.displayName("J"))
        assertNull(Validate.displayName("Jan"))
    }

    @Test
    fun `personName accepts letters and spaces and rejects symbols`() {
        assertNull(Validate.personName(R.string.field_first_name, "Jan"))
        assertNull(Validate.personName(R.string.field_last_name, "Nováková-Černá"))
        assertNotNull(Validate.personName(R.string.field_first_name, ""))
        assertNotNull(Validate.personName(R.string.field_first_name, "J"))
        assertNotNull(Validate.personName(R.string.field_first_name, "Jan 123"))
        // Hláška nese i název pole, aby obrazovka mohla vypsat „Jméno je povinné.“
        assertEquals(
            Validate.Problem(R.string.err_field_required, R.string.field_first_name),
            Validate.personName(R.string.field_first_name, ""),
        )
    }

    @Test
    fun `requiredChoice requires selected spinner value`() {
        assertNotNull(Validate.requiredChoice(R.string.category_label, ""))
        assertNull(Validate.requiredChoice(R.string.category_label, "sport"))
    }

    @Test
    fun `price rejects unrealistically high value`() {
        assertNotNull(Validate.price("100000001"))
        assertNull(Validate.price("100000000"))
    }

    @Test
    fun `title requires at least three characters`() {
        assertNotNull(Validate.title("ab"))
        assertNull(Validate.title("Stole"))
    }

    @Test
    fun `description requires at least ten characters`() {
        assertNotNull(Validate.description("krátké"))
        assertNull(Validate.description("Dřevěný stůl v dobrém stavu."))
    }

    @Test
    fun `price accepts crowns with up to two decimals in range`() {
        assertNull(Validate.price("1500"))
        assertNull(Validate.price(" 42 "))
        assertNull(Validate.price("1999,90"))
        assertNull(Validate.price("1999.9"))
        assertNull(Validate.price("0,01"))
        assertNull(Validate.price("100 000 000,00"))
        assertNotNull(Validate.price(""))
        assertNotNull(Validate.price("0"))
        assertNotNull(Validate.price("0,00"))
        assertNotNull(Validate.price("-5"))
        assertNotNull(Validate.price("12.345"))
        assertNotNull(Validate.price("1,230"))
        assertNotNull(Validate.price("100000000,01"))
        assertNotNull(Validate.price("abc"))
    }

    @Test
    fun `optionalPrice allows empty filter`() {
        assertNull(Validate.optionalPrice(""))
        assertNull(Validate.optionalPrice("1500,50"))
        assertNotNull(Validate.optionalPrice("1,234"))
    }

    @Test
    fun `city requires two characters`() {
        assertNotNull(Validate.city("P"))
        assertNull(Validate.city("Praha"))
    }

    @Test
    fun `postalCode accepts both czech formats`() {
        assertNull(Validate.postalCode("11000"))
        assertNull(Validate.postalCode("110 00"))
        assertNotNull(Validate.postalCode("1100"))
        assertNotNull(Validate.postalCode(""))
    }

    @Test
    fun `ibanCompact strips separators and uppercases`() {
        assertEquals("CZ6508000000192000145399", Validate.ibanCompact("cz65 0800-0000 1920 0014 5399"))
    }

    @Test
    fun `ibanValid verifies the mod-97 checksum`() {
        // Referenční český IBAN s platným kontrolním součtem.
        assertTrue(Validate.ibanValid("CZ6508000000192000145399"))
        assertTrue(Validate.ibanValid("cz65 0800 0000 1920 0014 5399"))
        // Změna jedné číslice součet zruší.
        assertFalse(Validate.ibanValid("CZ6508000000192000145398"))
    }

    @Test
    fun `iban reports czech specific problems`() {
        assertNotNull(Validate.iban(""))
        assertNotNull(Validate.iban("CZ6508"))
        assertEquals(R.string.err_iban_checksum, Validate.iban("CZ6508000000192000145398")?.message)
        assertNull(Validate.iban("CZ6508000000192000145399"))
        // obecný IBAN mimo CZ prochází stejným mod-97 jako web
        assertNull(Validate.iban("DE89370400440532013000"))
    }

    @Test
    fun `dateOfBirth requires past date and age 15`() {
        val today = java.time.LocalDate.now()
        assertNotNull(Validate.dateOfBirth(""))
        assertNotNull(Validate.dateOfBirth("ne-datum"))
        assertNotNull(Validate.dateOfBirth(today.plusDays(1).toString()))
        assertNotNull(Validate.dateOfBirth(today.minusYears(10).toString()))
        assertNull(Validate.dateOfBirth(today.minusYears(30).toString()))
        assertNull(Validate.dateOfBirth("1990-05-05"))
    }
}