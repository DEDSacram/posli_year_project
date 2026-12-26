package cz.bazar.android.util

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import java.util.Locale

object ListingHints {

    /**
     * Převede název souboru (např. `IMG_20260501_123000.jpg` nebo `kolo-author-29-velikost-L.webp`)
     * na čitelný návrh názvu inzerátu, nebo vrátí prázdný řetězec, jde-li jen o generický název fotky.
     */
    fun suggestTitleFromUri(resolver: ContentResolver, uri: Uri): String {
        val rawName = queryDisplayName(resolver, uri) ?: return ""
        val withoutExt = rawName.substringBeforeLast('.', missingDelimiterValue = rawName).trim()
        if (withoutExt.isEmpty()) return ""

        // Typické názvy z foťáků/screenshotů (IMG_..., DSC..., Screenshot_..., PXL_...)
        val cameraOnly = Regex(
            "^(img|dsc|pxl|mvimg|screenshot|fb_img|whatsapp_image)[_\\-\\s]?\\d+[\\d_\\-]*$",
            RegexOption.IGNORE_CASE,
        )
        if (cameraOnly.matches(withoutExt)) return ""

        val cleaned = withoutExt
            .replace(Regex("[_\\-]+"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()

        if (cleaned.length < 3 || cleaned.all { it.isDigit() || it.isWhitespace() }) return ""
        return cleaned.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale("cs", "CZ")) else ch.toString()
        }
    }

    private fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? {
        return try {
            resolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val idx = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if (idx >= 0 && !c.isNull(idx)) c.getString(idx) else null
                } else {
                    null
                }
            }
        } catch (_: Exception) {
            null
        }
    }
}