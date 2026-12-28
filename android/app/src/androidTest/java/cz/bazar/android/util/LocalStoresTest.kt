package cz.bazar.android.util

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Lokální úložiště v telefonu (SharedPreferences): naposledy zobrazené, oblíbené hosta
 * a rozepsaný koncept inzerátu. Běží na emulátoru, protože potřebuje skutečný Context.
 */
@RunWith(AndroidJUnit4::class)
class LocalStoresTest {

    private val ctx: Context = ApplicationProvider.getApplicationContext()

    @Before
    fun setUp() {
        RecentStore.clear(ctx)
        GuestFavorites.clear(ctx)
        ListingDraftStore.clear(ctx, null)
        ListingDraftStore.clear(ctx, 42L)
    }

    @Test
    fun recent_newestFirstWithoutDuplicates() {
        RecentStore.add(ctx, 1)
        RecentStore.add(ctx, 2)
        RecentStore.add(ctx, 1)

        assertEquals(listOf(1L, 2L), RecentStore.ids(ctx))
    }

    @Test
    fun recent_keepsOnlyLastEight() {
        (1L..10L).forEach { RecentStore.add(ctx, it) }

        assertEquals((10L downTo 3L).toList(), RecentStore.ids(ctx))
    }

    @Test
    fun recent_ignoresInvalidIds() {
        RecentStore.add(ctx, 0)
        RecentStore.add(ctx, -5)

        assertTrue(RecentStore.ids(ctx).isEmpty())
    }

    @Test
    fun guestFavorites_toggleAddsAndRemoves() {
        assertTrue(GuestFavorites.toggle(ctx, 7))
        assertTrue(GuestFavorites.isFavorite(ctx, 7))

        assertFalse(GuestFavorites.toggle(ctx, 7))
        assertFalse(GuestFavorites.isFavorite(ctx, 7))
    }

    @Test
    fun guestFavorites_newestFirstAndRemoveOne() {
        GuestFavorites.toggle(ctx, 1)
        GuestFavorites.toggle(ctx, 2)
        GuestFavorites.toggle(ctx, 3)
        GuestFavorites.remove(ctx, 2)

        assertEquals(listOf(3L, 1L), GuestFavorites.ids(ctx))
    }

    @Test
    fun draft_savedAndLoadedPerUser() {
        val draft = ListingDraftStore.Draft(title = "Kolo", price = "1500", category = "sport", lat = 50.08, lon = 14.42)
        ListingDraftStore.save(ctx, 42L, draft)

        val loaded = ListingDraftStore.load(ctx, 42L)
        assertEquals("Kolo", loaded?.title)
        assertEquals("1500", loaded?.price)
        assertEquals(50.08, loaded?.lat ?: 0.0, 0.0001)
        // Koncept jiného uživatele (tady hosta) se nesmí ukázat.
        assertNull(ListingDraftStore.load(ctx, null))
    }

    @Test
    fun draft_emptyDraftDeletesSavedOne() {
        ListingDraftStore.save(ctx, null, ListingDraftStore.Draft(title = "Kolo"))
        ListingDraftStore.save(ctx, null, ListingDraftStore.Draft())

        assertNull(ListingDraftStore.load(ctx, null))
    }
}