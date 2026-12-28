package cz.bazar.android.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.util.LruCache
import android.widget.ImageView
import java.lang.ref.WeakReference
import java.net.HttpURLConnection
import java.net.URL
import cz.bazar.android.api.BazarClient
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors

/**
 * Jednoduchý loader obrázků inzerátů s paměťovou cache.
 * Backend drží fotky jako binární data, proto není co cachovat v HTTP klientovi.
 *
 * Stahuje se jen potřebná velikost ([ImageVariant]): miniatury jako `thumb`,
 * detail jako `medium`, plná velikost jen v galerii na celou obrazovku.
 * Podle velikosti v URL se volí i limit dekódování bitmapy do paměti.
 */
object ImageLoader {

    /** 1/8 paměti aplikace, aspoň 8 MB — vejde se několik fotek v detailu i miniatury. */
    private val MAX_CACHE_BYTES =
        (Runtime.getRuntime().maxMemory() / 8).coerceIn(8L * 1024 * 1024, Int.MAX_VALUE.toLong()).toInt()

    /** Náhled vybrané (ještě nenahrané) fotky z galerie telefonu. */
    private const val LOCAL_PREVIEW_MAX_SIDE = 1024
    private const val MAX_DOWNLOAD_BYTES = 6 * 1024 * 1024

    private val cache = object : LruCache<String, Bitmap>(MAX_CACHE_BYTES) {
        override fun sizeOf(key: String, value: Bitmap): Int = value.byteCount
    }

    private val pool = Executors.newFixedThreadPool(3)
    private val main = Handler(Looper.getMainLooper())

    private val lock = Any()
    private val inFlight =
        mutableMapOf<String, MutableList<WeakReference<ImageView>>>()

    /** URL fotky v požadované velikosti; bez [variant] plná velikost (zpětná kompatibilita). */
    fun url(base: String, listingId: Long, imgId: Long, variant: ImageVariant = ImageVariant.FULL): String =
        ImageVariant.url(base, listingId, imgId, variant)

    fun load(view: ImageView, url: String, client: BazarClient) {
        // Klíč cache zahrnuje identitu — dokončená fotka nesmí po odhlášení
        // zůstat viditelná hostovi z paměťové cache.
        val cacheKey = url + "@" + (client.userId()?.toString() ?: "anon")
        view.tag = cacheKey

        cache.get(cacheKey)?.let {
            view.setImageBitmap(it)
            return
        }

        view.setImageResource(android.R.color.darker_gray)

        synchronized(lock) {
            val existing = inFlight[cacheKey]

            if (existing != null) {
                if (existing.none { it.get() === view }) {
                    existing.add(WeakReference(view))
                }
                return
            }

            inFlight[cacheKey] = mutableListOf(WeakReference(view))
        }

        pool.execute {
            var bitmap: Bitmap? = null

            try {
                bitmap = download(url, client)
                if (bitmap != null) {
                    cache.put(cacheKey, bitmap)
                }
            } catch (_: Exception) {
                // Při chybě zůstane placeholder.
            }

            val targets = synchronized(lock) {
                inFlight.remove(cacheKey)?.toList() ?: emptyList()
            }

            if (bitmap != null) {
                main.post {
                    targets.forEach { reference ->
                        val imageView = reference.get()
                        if (imageView != null && imageView.tag == cacheKey) {
                            imageView.setImageBitmap(bitmap)
                        }
                    }
                }
            }
        }
    }

    /**
     * Lokální náhled vybrané fotky (content:// URI) před nahráním. Dekóduje přímo
     * ze streamu se samplingem — velkou fotku nenačítá celou do paměti, takže
     * náhled funguje i pro soubory nad [MAX_DOWNLOAD_BYTES].
     */
    fun loadLocal(context: Context, view: ImageView, uri: Uri) {
        val cacheKey = "local:" + uri + "@" + (view.width * 1000 + view.height)
        view.tag = cacheKey
        cache.get(cacheKey)?.let {
            view.setImageBitmap(it)
            return
        }
        view.setImageResource(android.R.color.darker_gray)
        val appContext = context.applicationContext
        pool.execute {
            var bitmap: Bitmap? = null
            try {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                appContext.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it, null, bounds)
                }
                if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                    var sample = 1
                    while (
                        bounds.outWidth / sample > LOCAL_PREVIEW_MAX_SIDE ||
                        bounds.outHeight / sample > LOCAL_PREVIEW_MAX_SIDE
                    ) {
                        sample *= 2
                    }
                    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
                    bitmap = appContext.contentResolver.openInputStream(uri)?.use {
                        BitmapFactory.decodeStream(it, null, opts)
                    }
                    if (bitmap != null) cache.put(cacheKey, bitmap)
                }
            } catch (_: Exception) {
                // placeholder zůstane
            }
            if (bitmap != null) {
                main.post {
                    if (view.tag == cacheKey) view.setImageBitmap(bitmap)
                }
            }
        }
    }

    private fun download(url: String, client: BazarClient): Bitmap? {
        val maxSide = ImageVariant.fromUrl(url).maxDecodeSide
        val (status, bytes) = fetch(url, client.token())
        if (status == 401 && refreshOnce(client)) {
            val (retryStatus, retryBytes) = fetch(url, client.token())
            if (retryStatus == 200 && retryBytes != null) return decode(retryBytes, maxSide)
            return null
        }
        if (status != 200 || bytes == null) return null
        return decode(bytes, maxSide)
    }

    /** Jednorázové obnovení tokenu pro potřeby stahování fotek (volá se mimo UI vlákno). */
    private fun refreshOnce(client: BazarClient): Boolean {
        val refresh = client.refreshToken() ?: return false
        return try {
            val resp = client.api().refresh(mapOf("refreshToken" to refresh)).execute()
            val body = if (resp.isSuccessful) resp.body() else null
            if (body == null) {
                client.clearAuth()
                false
            } else {
                val access = J.str(body, "token")
                val newRefresh = J.str(body, "refreshToken").ifBlank { refresh }
                if (access.isBlank()) {
                    client.clearAuth()
                    false
                } else {
                    client.saveAuth(J.lng(body, "id"), access, newRefresh)
                    true
                }
            }
        } catch (e: Exception) {
            false
        }
    }

    /** GET s Authorization a tvrdým stropem na stažená data. */
    private fun fetch(url: String, token: String?): Pair<Int, ByteArray?> {
        val connection = URL(url).openConnection() as HttpURLConnection
        connection.connectTimeout = 10_000
        connection.readTimeout = 15_000
        if (!token.isNullOrBlank()) connection.setRequestProperty("Authorization", "Bearer $token")
        return try {
            val code = connection.responseCode
            if (code != 200) return code to null
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            var total = 0
            connection.inputStream.use { input ->
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    total += n
                    if (total > MAX_DOWNLOAD_BYTES) return code to null
                    out.write(buffer, 0, n)
                }
            }
            code to out.toByteArray()
        } finally {
            connection.disconnect()
        }
    }

    /** Dekóduje se samplingem tak, aby delší strana nepřesáhla [maxSide] (šetří paměť). */
    private fun decode(bytes: ByteArray, maxSide: Int): Bitmap? {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)

        var sampleSize = 1
        while (
            bounds.outWidth / sampleSize > maxSide ||
            bounds.outHeight / sampleSize > maxSide
        ) {
            sampleSize *= 2
        }

        val options = BitmapFactory.Options().apply {
            inSampleSize = sampleSize
        }
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.size, options)
    }
}