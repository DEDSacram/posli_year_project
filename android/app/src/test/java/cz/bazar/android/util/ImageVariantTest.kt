package cz.bazar.android.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Velikosti fotek z backendu (thumb/medium/full) — stejné URL jako na webu. */
class ImageVariantTest {

    private val base = "https://bazar.example.cz/api"

    @Test
    fun `url adds variant query except for full size`() {
        assertEquals(
            "$base/listings/7/images/42?variant=thumb",
            ImageVariant.url(base, 7, 42, ImageVariant.THUMB),
        )
        assertEquals(
            "$base/listings/7/images/42?variant=medium",
            ImageVariant.url(base, 7, 42, ImageVariant.MEDIUM),
        )
        assertEquals("$base/listings/7/images/42", ImageVariant.url(base, 7, 42, ImageVariant.FULL))
    }

    @Test
    fun `variant is read back from url`() {
        ImageVariant.entries.forEach { variant ->
            assertEquals(variant, ImageVariant.fromUrl(ImageVariant.url(base, 7, 42, variant)))
        }
    }

    @Test
    fun `unknown or missing variant means full size`() {
        assertEquals(ImageVariant.FULL, ImageVariant.fromUrl("$base/listings/7/images/42"))
        assertEquals(ImageVariant.FULL, ImageVariant.fromUrl("$base/listings/7/images/42?variant=huge"))
        assertEquals(ImageVariant.THUMB, ImageVariant.fromUrl("$base/listings/7/images/42?x=1&variant=thumb"))
    }

    @Test
    fun `smaller variants decode to smaller bitmaps`() {
        assertTrue(ImageVariant.THUMB.maxDecodeSide < ImageVariant.MEDIUM.maxDecodeSide)
        assertTrue(ImageVariant.MEDIUM.maxDecodeSide < ImageVariant.FULL.maxDecodeSide)
    }
}