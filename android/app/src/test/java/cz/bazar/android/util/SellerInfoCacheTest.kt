package cz.bazar.android.util

import org.junit.Assert.assertEquals
import org.junit.Test

/** Hvězdičky u prodejce: zaokrouhlení průměru a vždy přesně 5 znaků. */
class SellerInfoCacheTest {

    @Test
    fun `stars round average to whole stars`() {
        assertEquals("★★★☆☆", SellerInfoCache.stars(3.4))
        assertEquals("★★★★☆", SellerInfoCache.stars(3.5))
        assertEquals("★★★★★", SellerInfoCache.stars(4.6))
    }

    @Test
    fun `stars are clamped to 0 to 5`() {
        assertEquals("☆☆☆☆☆", SellerInfoCache.stars(0.0))
        assertEquals("☆☆☆☆☆", SellerInfoCache.stars(-2.0))
        assertEquals("★★★★★", SellerInfoCache.stars(7.0))
    }
}