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
 * Fotky se před nahráním komprimují (viz [ImageCompressor]); limity odpovídají
 * serveru: max. [MAX_PHOTOS] fotek, finální strop [MAX_BYTES].
 */
object Photos {

    const val MAX_PHOTOS = 10

    /** Finální pojistka uploadu — limit backendu; komprese cílí na [ImageCompressor.MAX_OUTPUT_BYTES]. */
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
     * Načte fotku, podle potřeby zkomprimuje a připraví ji jako multipart `file`.
     * Blokující — volat mimo UI vlákno. Malé fotky (viz [ImageCompressor.plan])
     * jdou ven jako originál, zbytek se komprimuje na JPEG (max
     * [ImageCompressor.MAX_DIMENSION] px, EXIF/GPS zahozeno, orientace vpravena).
     * Velikost ověří z metadat dřív, než fotku celou načte do paměti.
     */
    fun readPart(resolver: ContentResolver, uri: Uri): Read {
        return try {
            val declaredSize = Files.uriSize(resolver, uri)
            if (declaredSize != null && declaredSize > ImageCompressor.MAX_INPUT_BYTES) {
                return Read.Error(R.string.photo_input_too_large)
            }
            val original = resolver.openInputStream(uri)?.use { it.readBytes() }
                ?: return Read.Error(R.string.photo_read_failed)
            if (original.size > ImageCompressor.MAX_INPUT_BYTES) {
                return Read.Error(R.string.photo_input_too_large)
            }
            val dims = ImageCompressor.dimensions(original)
            val plan = ImageCompressor.plan(original.size.toLong(), dims?.width, dims?.height)
            val bytes: ByteArray
            val mime: String
            val fileName: String
            if (plan is ImageCompressor.Plan.SkipOriginal) {
                bytes = original
                val declared = resolver.getType(uri).orEmpty().lowercase()
                mime = if (declared == "image/jpeg" || declared == "image/png" || declared == "image/webp") declared
                else Files.sniffMime(bytes) ?: declared.ifEmpty { "image/jpeg" }
                fileName = "photo"
            } else {
                bytes = ImageCompressor.compress(original)
                if (bytes.size > MAX_BYTES) return Read.Error(R.string.photo_too_large)
                mime = "image/jpeg"
                fileName = "photo.jpg"
            }
            Read.Ok(
                MultipartBody.Part.createFormData(
                    "file",
                    fileName,
                    bytes.toRequestBody(mime.toMediaTypeOrNull()),
                ),
            )
        } catch (e: ImageCompressor.CompressException) {
            Read.Error(e.messageRes, e.message)
        } catch (e: Exception) {
            Read.Error(R.string.photo_read_failed, e.message)
        }
    }
}