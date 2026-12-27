package cz.bazar.android.util

import android.content.ContentResolver
import android.content.Intent
import android.net.Uri
import androidx.annotation.StringRes
import cz.bazar.android.R
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody

/**
 * Fotky inzerátu — společné pro vložení (SellFragment) i úpravu (EditActivity).
 * Limity odpovídají serveru: max. [MAX_PHOTOS] fotek po [MAX_BYTES].
 */
object Photos {

    const val MAX_PHOTOS = 10
    const val MAX_BYTES = 5 * 1024 * 1024

    sealed class Read {
        class Ok(val part: MultipartBody.Part) : Read()
        class Error(@StringRes val messageRes: Int, val detail: String? = null) : Read()
    }

    /** Intent pro výběr jedné fotky z galerie. */
    fun pickIntent(chooserTitle: String): Intent =
        Intent.createChooser(
            Intent(Intent.ACTION_GET_CONTENT).apply { type = "image/*" },
            chooserTitle,
        )

    /**
     * Načte fotku a připraví ji jako multipart `file`. Blokující — volat mimo UI vlákno.
     * Velikost ověří z metadat dřív, než fotku celou načte do paměti.
     */
    fun readPart(resolver: ContentResolver, uri: Uri): Read {
        return try {
            val declaredSize = Files.uriSize(resolver, uri)
            if (declaredSize != null && declaredSize > MAX_BYTES) return Read.Error(R.string.photo_too_large)
            val bytes = resolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return Read.Error(R.string.photo_read_failed)
            if (bytes.size > MAX_BYTES) return Read.Error(R.string.photo_too_large)
            val declared = resolver.getType(uri).orEmpty().lowercase()
            val mime = if (declared == "image/jpeg" || declared == "image/png" || declared == "image/webp") declared
            else Files.sniffMime(bytes) ?: declared.ifEmpty { "image/jpeg" }
            Read.Ok(
                MultipartBody.Part.createFormData(
                    "file",
                    "photo",
                    bytes.toRequestBody(mime.toMediaTypeOrNull()),
                ),
            )
        } catch (e: Exception) {
            Read.Error(R.string.photo_read_failed, e.message)
        }
    }
}