package cz.bazar.android.util

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Koncept inzerátu se ukládá jen tehdy, když v něm uživatel něco vyplnil. */
class ListingDraftTest {

    @Test
    fun `empty or whitespace draft is not worth saving`() {
        assertFalse(ListingDraftStore.Draft().isMeaningful())
        assertFalse(ListingDraftStore.Draft(title = "   ", city = " ").isMeaningful())
    }

    @Test
    fun `any filled field makes draft meaningful`() {
        assertTrue(ListingDraftStore.Draft(title = "Kolo").isMeaningful())
        assertTrue(ListingDraftStore.Draft(price = "1500").isMeaningful())
        assertTrue(ListingDraftStore.Draft(category = "sport").isMeaningful())
        assertTrue(ListingDraftStore.Draft(zip = "11000").isMeaningful())
    }

    @Test
    fun `map position alone is not a draft`() {
        // Poloha se dá nastavit jedním klepnutím do mapy — sama o sobě koncept nezakládá.
        assertFalse(ListingDraftStore.Draft(lat = 50.08, lon = 14.42).isMeaningful())
    }
}