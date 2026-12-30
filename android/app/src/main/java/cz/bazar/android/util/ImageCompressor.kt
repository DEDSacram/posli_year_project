package cz.bazar.android.util

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import androidx.annotation.StringRes
import androidx.exifinterface.media.ExifInterface
import cz.bazar.android.R
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import kotlin.math.roundToInt

/**
 * Automatické zmenšování fotek před nahráním na backend — android obdoba
 * `frontend/src/imageUtils.ts` (stejná specifikace): backend akceptuje JPEG/PNG/WebP
 * do 5 MB, takže fotky z foťáků (12+ Mpx, často 5+ MB) buď upload selže, nebo
 * zbytečně zabírají přenos i místo. Fotka se zde dekóduje, zmenší na
 * [MAX_DIMENSION] px a překóduje na JPEG — výsledek bývá řádově stovek kB.
 *
 * Bonus: překódování zahodí EXIF/GPS metadata ještě před odesláním a orientaci
 * fotky vpraví do pixelů. Server „čistý" JPEG (bez EXIF, ≤ 2048 px) uloží bez
 * překódování; PNG/WebP a soubory s metadaty nebo nad limitem normalizuje.
 */
object ImageCompressor {

    /** Maximální rozměr delší strany výstupního obrázku. */
    const val MAX_DIMENSION = 2048

    /** Cílová velikost výstupu — rezerva vůči 5MB limitu backendu. */
    const val MAX_OUTPUT_BYTES = 4 * 1024 * 1024

    /** Soubory do této velikosti (a pod MAX_DIMENSION) se nepřekódují — žádná ztráta kvality. */
    const val SKIP_THRESHOLD_BYTES = 1024 * 1024

    /** Vstupní strop při výběru — dekódování většího souboru už smysl nedává (parita s webem). */
    const val MAX_INPUT_BYTES = 25 * 1024 * 1024

    /** Postupně snižovaná kvalita JPEG (0–100), když výsledek nepřesahuje MAX_OUTPUT_BYTES. */
    val QUALITY_LADDER = intArrayOf(82, 70, 60)

    /** Dole nohy dalšího zmenšování, když ani nejhorší kvalita nestačí. */
    private const val MIN_DIMENSION = 512
    private const val DOWNSCALE_FACTOR = 0.7

    data class Dimensions(val width: Int, val height: Int)

    /** Rozhodnutí pro [Photos.readPart]: poslat originál nebo komprimovat na cílové rozměry. */
    sealed class Plan {
        object SkipOriginal : Plan()
        data class Compress(val width: Int, val height: Int) : Plan()
    }

    /** Selhání komprese s českou hláškou pro uživatele. */
    class CompressException(
        @StringRes val messageRes: Int,
        message: String,
    ) : Exception(message)

    /** Cílové rozměry po zmenšení na maxDimension delší stranu; zachovává poměr, nezvětšuje. */
    fun targetDimensions(width: Int, height: Int, maxDimension: Int = MAX_DIMENSION): Dimensions {
        val longest = maxOf(width, height)
        if (width <= 0 || height <= 0 || longest <= maxDimension) return Dimensions(width, height)
        val scale = maxDimension.toDouble() / longest
        return Dimensions(
            maxOf(1, (width * scale).roundToInt()),
            maxOf(1, (height * scale).roundToInt()),
        )
    }

    /** Další zmenšení, když ani celá škála kvalit ([QUALITY_LADDER]) nestačí; null = jsme dole ([MIN_DIMENSION]). */
    fun shrink(width: Int, height: Int): Dimensions? {
        val longest = maxOf(width, height)
        if (longest <= MIN_DIMENSION) return null
        val scale = maxOf(MIN_DIMENSION.toDouble() / longest, DOWNSCALE_FACTOR)
        return Dimensions(
            maxOf(1, (width * scale).roundToInt()),
            maxOf(1, (height * scale).roundToInt()),
        )
    }

    /** Rozměry z bajtů bez načítání pixelů do paměti (jen hlavička); null, když to není obrázek. */
    fun dimensions(bytes: ByteArray): Dimensions? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        return Dimensions(bounds.outWidth, bounds.outHeight)
    }

    /**
     * Rozhodnutí podle velikosti souboru a rozměrů (parita s webem — `shouldSkipCompression`).
     * Když rozměry neznáme (není co dekódovat), soubor předělávat budeme — original ven.
     */
    fun plan(sizeBytes: Long, width: Int?, height: Int?): Plan {
        if (width == null || height == null) return Plan.SkipOriginal
        val small = sizeBytes <= SKIP_THRESHOLD_BYTES
        val withinDims = maxOf(width, height) <= MAX_DIMENSION
        return if (small && withinDims) {
            Plan.SkipOriginal
        } else {
            val target = targetDimensions(width, height)
            Plan.Compress(target.width, target.height)
        }
    }

    /**
     * Zmenší fotku: max [MAX_DIMENSION] px na delší straně, výstup JPEG (cíl
     * [MAX_OUTPUT_BYTES], jinak kvalita dolů dle [QUALITY_LADDER] a event. další
     * zmenšení). Zahazuje EXIF/GPS a vpravuje orientaci z metadat. Volat mimo UI vlákno.
     *
     * @throws CompressException s českou hláškou, pokud obrázek nelze dekódovat nebo zpracovat.
     */
    fun compress(bytes: ByteArray): ByteArray {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
            throw CompressException(R.string.photo_read_failed, "Obrázek se nepodařilo načíst.")
        }
        val orientation = readOrientation(bytes)
        // Sampling (mocnina two) ať dekódované pixely nepřesahují potřebnou velikost —
        // ochrana před OOM na 48Mpx fotkách z foťáků.
        val target = targetDimensions(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (
            bounds.outWidth / (sample * 2) >= target.width &&
            bounds.outHeight / (sample * 2) >= target.height
        ) {
            sample *= 2
        }
        val decoded = BitmapFactory.decodeByteArray(
            bytes, 0, bytes.size,
            BitmapFactory.Options().apply { inSampleSize = sample },
        ) ?: throw CompressException(R.string.photo_read_failed, "Obrázek se nepodařilo načíst.")
        try {
            val oriented = applyOrientation(decoded, orientation)
            try {
                val start = targetDimensions(oriented.width, oriented.height)
                var width = start.width
                var height = start.height
                var best: ByteArray? = null
                while (true) {
                    val scaled = scaleTo(oriented, width, height)
                    try {
                        for (quality in QUALITY_LADDER) {
                            val encoded = encodeJpeg(scaled, quality) ?: continue
                            val current = best
                            if (current == null || encoded.size < current.size) best = encoded
                            if (encoded.size <= MAX_OUTPUT_BYTES) return encoded
                        }
                    } finally {
                        if (scaled !== oriented) scaled.recycle()
                    }
                    val next = shrink(width, height) ?: break
                    width = next.width
                    height = next.height
                }
                // Patologický případ (reálné fotky z foťáku k tomu nikdy nedojdou): vrátíme
                // nejmenší výsledek, finální 5MB pojistku řeší až volající.
                return best
                    ?: throw CompressException(R.string.photo_compress_failed, "Obrázek se nepodařilo zpracovat.")
            } finally {
                if (oriented !== decoded) oriented.recycle()
            }
        } finally {
            decoded.recycle()
        }
    }

    private fun readOrientation(bytes: ByteArray): Int = try {
        ByteArrayInputStream(bytes).use {
            ExifInterface(it)
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }
    } catch (_: Exception) {
        // PNG/WebP s EXIF nepracují — orientace řeší rozměry.
        ExifInterface.ORIENTATION_NORMAL
    }

    /** Vpraví EXIF orientaci do pixelů; výsledek už žádné metadata neobsahuje (EXIF/GPS ven). */
    private fun applyOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_NORMAL -> return bitmap
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postScale(1f, -1f)
                matrix.postRotate(-90f)
            }
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postScale(-1f, 1f)
                matrix.postRotate(-90f)
            }
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(-90f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    /** Zmenšení na cílové rozměry; bílé pozadí — JPEG nemá transparentnost (PNG s alfa se překreslí bíle). */
    private fun scaleTo(source: Bitmap, width: Int, height: Int): Bitmap {
        if (width == source.width && height == source.height) return source
        val out = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(
            source,
            null,
            RectF(0f, 0f, width.toFloat(), height.toFloat()),
            Paint(Paint.FILTER_BITMAP_FLAG),
        )
        return out
    }

    private fun encodeJpeg(bitmap: Bitmap, quality: Int): ByteArray? {
        val out = ByteArrayOutputStream()
        return if (bitmap.compress(Bitmap.CompressFormat.JPEG, quality, out) && out.size() > 0) {
            out.toByteArray()
        } else {
            null
        }
    }
}