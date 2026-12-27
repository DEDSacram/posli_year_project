package cz.bazar.android.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Testy rozhodovací logiky [ImageCompressor] — bitmap operace (dekódování,
 * kompresi) na JVM neověřitelé, proto se testují čisté helpery a konstanty
 * (obdoba `frontend/src/imageUtils.test.ts`).
 */
class ImageCompressorTest {

    // -- targetDimensions -------------------------------------------------

    @Test
    fun `targetDimensions sets longest side to max`() {
        val d = ImageCompressor.targetDimensions(4000, 3000)
        assertEquals(2048, d.width)
        assertEquals(1536, d.height)
    }

    @Test
    fun `targetDimensions works for portrait`() {
        val d = ImageCompressor.targetDimensions(3000, 4000)
        assertEquals(1536, d.width)
        assertEquals(2048, d.height)
    }

    @Test
    fun `targetDimensions never enlarges`() {
        val d = ImageCompressor.targetDimensions(1000, 800)
        assertEquals(1000, d.width)
        assertEquals(800, d.height)
    }

    @Test
    fun `targetDimensions returns invalid input unchanged`() {
        val d = ImageCompressor.targetDimensions(0, 100)
        assertEquals(0, d.width)
        assertEquals(100, d.height)
    }

    @Test
    fun `targetDimensions respects custom max`() {
        val d = ImageCompressor.targetDimensions(4000, 3000, maxDimension = 1000)
        assertEquals(1000, d.width)
        assertEquals(750, d.height)
    }

    // -- shrink -------------------------------------------------------------

    @Test
    fun `shrink applies downscale factor`() {
        val d = ImageCompressor.shrink(2048, 1536)
        assertEquals(1434, d?.width)
        assertEquals(1075, d?.height)
    }

    @Test
    fun `shrink stops at min dimension`() {
        assertNull(ImageCompressor.shrink(512, 384))
    }

    @Test
    fun `shrink clamps small longest side to min dimension`() {
        val d = ImageCompressor.shrink(600, 50)
        assertEquals(512, d?.width)
        assertEquals(43, d?.height)
    }

    // -- plan ---------------------------------------------------------------

    @Test
    fun `plan skips small file within dimensions`() {
        assertTrue(ImageCompressor.plan(500 * 1024, 1000, 800) is ImageCompressor.Plan.SkipOriginal)
    }

    @Test
    fun `plan skips file at exactly threshold`() {
        assertTrue(ImageCompressor.plan(ImageCompressor.SKIP_THRESHOLD_BYTES.toLong(), 2048, 1536) is ImageCompressor.Plan.SkipOriginal)
    }

    @Test
    fun `plan compresses file over threshold`() {
        val plan = ImageCompressor.plan(5 * 1024 * 1024, 4000, 3000)
        assertTrue(plan is ImageCompressor.Plan.Compress)
        assertEquals(2048, (plan as ImageCompressor.Plan.Compress).width)
        assertEquals(1536, plan.height)
    }

    @Test
    fun `plan compresses big dimensions even for small file`() {
        assertTrue(ImageCompressor.plan(500 * 1024, 3000, 2000) is ImageCompressor.Plan.Compress)
    }

    @Test
    fun `plan keeps original when dimensions unknown`() {
        assertTrue(ImageCompressor.plan(5 * 1024 * 1024, null, null) is ImageCompressor.Plan.SkipOriginal)
    }

    // -- konstanty (spekce — parita s webem, cíl uvnitř backendové obálky) --

    @Test
    fun `constants match the agreed spec`() {
        assertEquals(2048, ImageCompressor.MAX_DIMENSION)
        assertEquals(1024 * 1024, ImageCompressor.SKIP_THRESHOLD_BYTES)
        assertEquals(25 * 1024 * 1024, ImageCompressor.MAX_INPUT_BYTES)
        assertTrue(
            "cíl komprese musí být pod 5MB limitem backendu",
            ImageCompressor.MAX_OUTPUT_BYTES < 5 * 1024 * 1024,
        )
        assertEquals(listOf(82, 70, 60), ImageCompressor.QUALITY_LADDER.toList())
        assertEquals(5 * 1024 * 1024, Photos.MAX_BYTES)
    }
}