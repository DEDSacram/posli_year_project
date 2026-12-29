package cz.bazar.android.util

import org.junit.Assert.assertEquals
import org.junit.Test

/** Hodnocení se zobrazuje číselně jako 4/5 nebo 4.5/5 (jako web). */
class SellerInfoCacheTest {

    @Test
    fun `rating formats as numeric out of five`() {
        assertEquals("3.4/5", SellerInfoCache.formatRating(3.4))
        assertEquals("3.5/5", SellerInfoCache.formatRating(3.5))
        assertEquals("4.6/5", SellerInfoCache.formatRating(4.6))
        assertEquals("★ 4.5/5", SellerInfoCache.stars(4.5))
    }

    @Test
    fun `rating is clamped to 0 to 5`() {
        assertEquals("0/5", SellerInfoCache.formatRating(0.0))
        assertEquals("0/5", SellerInfoCache.formatRating(-2.0))
        assertEquals("5/5", SellerInfoCache.formatRating(7.0))
    }
}
