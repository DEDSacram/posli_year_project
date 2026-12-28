package cz.bazar.android.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kódy číselníků se posílají do API a musí sedět s webem (`components/options.ts`)
 * i s daty v databázi — překlep by tiše rozbil filtr nebo uložení inzerátu.
 */
class CatalogTest {

    @Test
    fun `category codes match web options`() {
        assertEquals(
            listOf("elektronika", "sport", "nabytok", "moda", "auto", "dum", "ostatni"),
            Catalog.CATEGORIES.map { it.first },
        )
    }

    @Test
    fun `spinner values start with empty choice and follow categories`() {
        assertEquals("", Catalog.CATEGORY_VALUES.first())
        assertEquals(Catalog.CATEGORIES.size + 1, Catalog.CATEGORY_VALUES.size)
        assertEquals("", Catalog.CONDITION_VALUES.first())
        assertEquals(Catalog.CONDITIONS.size + 1, Catalog.CONDITION_VALUES.size)
    }

    @Test
    fun `condition values are exactly what backend stores`() {
        assertEquals(listOf("Nové", "Výborný", "Velmi dobrý", "Dobrý"), Catalog.CONDITIONS.map { it.first })
    }

    @Test
    fun `sort values match search API`() {
        assertEquals(listOf("relevance", "newest", "priceAsc", "priceDesc"), Catalog.SORT_VALUES)
    }

    @Test
    fun `consent purposes match backend codes`() {
        assertEquals(
            listOf("marketing", "cookies", "analytics", "location"),
            Catalog.CONSENT_PURPOSES.map { it.code },
        )
    }

    @Test
    fun `every option has its own label resource`() {
        val labels = Catalog.CATEGORIES.map { it.second } +
                Catalog.CONDITIONS.map { it.second } +
                Catalog.SORTS.map { it.second } +
                Catalog.CONSENT_PURPOSES.flatMap { listOf(it.label, it.description) }
        assertTrue(labels.all { it != 0 })
        assertEquals(labels.size, labels.toSet().size)
    }
}