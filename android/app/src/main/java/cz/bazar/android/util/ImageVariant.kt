package cz.bazar.android.util

/**
 * Velikost fotky inzerátu, kterou vrací backend (`?variant=thumb|medium`, bez
 * parametru plná velikost) — stejně jako `ImageVariant` na webu:
 *
 * - [THUMB]  — karty v katalogu, miniatury v detailu a v úpravě (server: delší strana ≤ 320 px),
 * - [MEDIUM] — hlavní fotka v detailu, rychlý náhled, Google Lens (≤ 1280 px),
 * - [FULL]   — galerie na celou obrazovku se zoomem (serverový kanonický JPEG, ≤ 2048 px).
 *
 * Starší fotky bez vygenerovaných variant server doplní nebo vrátí větší velikost,
 * takže aplikace nemusí nic rozlišovat.
 *
 * @param query hodnota parametru `variant`; null = plná velikost bez parametru.
 * @param maxDecodeSide na kolik pixelů (delší strana) se bitmapa nejvýš dekóduje do paměti.
 */
enum class ImageVariant(val query: String?, val maxDecodeSide: Int) {
    THUMB("thumb", 400),
    MEDIUM("medium", 1280),
    FULL(null, 2048),
    ;

    companion object {
        /** URL fotky inzerátu v dané velikosti. */
        fun url(base: String, listingId: Long, imgId: Long, variant: ImageVariant): String {
            val plain = "$base/listings/$listingId/images/$imgId"
            return variant.query?.let { "$plain?variant=$it" } ?: plain
        }

        /** Velikost podle URL (pro volbu limitu dekódování v [ImageLoader]). */
        fun fromUrl(url: String): ImageVariant {
            val value = url.substringAfter("?", "")
                .split('&')
                .firstOrNull { it.startsWith("variant=") }
                ?.substringAfter('=')
            return entries.firstOrNull { it.query != null && it.query == value } ?: FULL
        }
    }
}