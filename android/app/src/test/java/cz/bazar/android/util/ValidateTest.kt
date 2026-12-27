package cz.bazar.android.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Validace vstupů před odesláním do API — musí souhlasit s pravidly backendu. */
class ValidateTest {

    @Test
    fun `email accepts valid addresses`() {
        assertEquals("", Validate.email("jan.novak@email.cz"))
        assertEquals("", Validate.email("  a@b.co  "))
    }

    @Test
    fun `email rejects malformed addresses`() {
        assertTrue(Validate.email("").isNotEmpty())
        assertTrue(Validate.email("jan@").isNotEmpty())
        assertTrue(Validate.email("jan@email").isNotEmpty())
        assertTrue(Validate.email("jan email@email.cz").isNotEmpty())
    }

    @Test
    fun `password requires eight characters`() {
        assertTrue(Validate.password("kratke").isNotEmpty())
        assertEquals("", Validate.password("dlouheheslo"))
    }

    @Test
    fun `displayName requires at least two characters`() {
        assertTrue(Validate.displayName("").isNotEmpty())
        assertTrue(Validate.displayName("J").isNotEmpty())
        assertEquals("", Validate.displayName("Jan"))
    }

    @Test
    fun `personName accepts letters and spaces and rejects symbols`() {
        assertEquals("", Validate.personName("Jméno", "Jan"))
        assertEquals("", Validate.personName("Příjmení", "Nováková-Černá"))
        assertTrue(Validate.personName("Jméno", "").isNotEmpty())
        assertTrue(Validate.personName("Jméno", "J").isNotEmpty())
        assertTrue(Validate.personName("Jméno", "Jan 123").isNotEmpty())
    }

    @Test
    fun `requiredChoice requires selected spinner value`() {
        assertTrue(Validate.requiredChoice("Kategorie", "").isNotEmpty())
        assertEquals("", Validate.requiredChoice("Kategorie", "sport"))
    }

    @Test
    fun `price rejects unrealistically high value`() {
        assertTrue(Validate.price("100000001").isNotEmpty())
        assertEquals("", Validate.price("100000000"))
    }

    @Test
    fun `title requires at least three characters`() {
        assertTrue(Validate.title("ab").isNotEmpty())
        assertEquals("", Validate.title("Stole"))
    }

    @Test
    fun `description requires at least ten characters`() {
        assertTrue(Validate.description("krátké").isNotEmpty())
        assertEquals("", Validate.description("Dřevěný stůl v dobrém stavu."))
    }

    @Test
    fun `price accepts crowns with up to two decimals in range`() {
        assertEquals("", Validate.price("1500"))
        assertEquals("", Validate.price(" 42 "))
        assertEquals("", Validate.price("1999,90"))
        assertEquals("", Validate.price("1999.9"))
        assertEquals("", Validate.price("0,01"))
        assertEquals("", Validate.price("100 000 000,00"))
        assertTrue(Validate.price("").isNotEmpty())
        assertTrue(Validate.price("0").isNotEmpty())
        assertTrue(Validate.price("0,00").isNotEmpty())
        assertTrue(Validate.price("-5").isNotEmpty())
        assertTrue(Validate.price("12.345").isNotEmpty())
        assertTrue(Validate.price("1,230").isNotEmpty())
        assertTrue(Validate.price("100000000,01").isNotEmpty())
        assertTrue(Validate.price("abc").isNotEmpty())
    }

    @Test
    fun `optionalPrice allows empty filter`() {
        assertEquals("", Validate.optionalPrice(""))
        assertEquals("", Validate.optionalPrice("1500,50"))
        assertTrue(Validate.optionalPrice("1,234").isNotEmpty())
    }

    @Test
    fun `city requires two characters`() {
        assertTrue(Validate.city("P").isNotEmpty())
        assertEquals("", Validate.city("Praha"))
    }

    @Test
    fun `postalCode accepts both czech formats`() {
        assertEquals("", Validate.postalCode("11000"))
        assertEquals("", Validate.postalCode("110 00"))
        assertTrue(Validate.postalCode("1100").isNotEmpty())
        assertTrue(Validate.postalCode("").isNotEmpty())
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
        assertTrue(Validate.iban("").isNotEmpty())
        assertTrue(Validate.iban("CZ6508").isNotEmpty())
        assertTrue(Validate.iban("CZ6508000000192000145398").contains("součtem"))
        assertEquals("", Validate.iban("CZ6508000000192000145399"))
        // obecný IBAN mimo CZ prochází stejným mod-97 jako web
        assertEquals("", Validate.iban("DE89370400440532013000"))
    }

    @Test
    fun `dateOfBirth requires past date and age 15`() {
        val today = java.time.LocalDate.now()
        assertTrue(Validate.dateOfBirth("").isNotEmpty())
        assertTrue(Validate.dateOfBirth("ne-datum").isNotEmpty())
        assertTrue(Validate.dateOfBirth(today.plusDays(1).toString()).isNotEmpty())
        assertTrue(Validate.dateOfBirth(today.minusYears(10).toString()).isNotEmpty())
        assertEquals("", Validate.dateOfBirth(today.minusYears(30).toString()))
        assertEquals("", Validate.dateOfBirth("1990-05-05"))
    }
}