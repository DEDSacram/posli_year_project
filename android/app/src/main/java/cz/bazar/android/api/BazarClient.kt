package cz.bazar.android.api

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import okhttp3.Authenticator
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.Route
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.io.IOException

/**
 * Normalizuje a ověří adresu serveru zadanou uživatelem.
 * HTTPS vždy; HTTP jen v debug buildu, nebo pro loopback/emulátor (10.0.2.2) —
 * v release buildu by jinak tokeny a hesla mířila na útočníkem určenou adresu přes HTTP.
 * @return normalizovaná adresa bez koncového lomítka, nebo null pro neplatné/v nepovolené URL.
 */
internal fun validateServerUrl(raw: String?, allowCleartext: Boolean): String? {
    val trimmed = raw.orEmpty().trim().trimEnd('/')
    if (trimmed.isEmpty()) return null
    val uri = try {
        java.net.URI(trimmed)
    } catch (e: Exception) {
        return null
    }
    val scheme = uri.scheme?.lowercase() ?: return null
    val host = uri.host?.lowercase() ?: return null
    if (host.isBlank()) return null
    val loopback = host == "localhost" || host == "127.0.0.1" || host == "10.0.2.2" || host == "::1"
    return when (scheme) {
        "https" -> trimmed
        "http" -> if (allowCleartext || loopback) trimmed else null
        else -> null
    }
}

/** Přečte seznam neprázdných řetězců z pole v payloadu JWT (bez ověření podpisu). */
internal fun jwtStringListClaim(token: String?, claim: String): List<String> {
    val payload = token?.split('.')?.getOrNull(1) ?: return emptyList()
    return try {
        val json = String(java.util.Base64.getUrlDecoder().decode(payload), Charsets.UTF_8)
        val value = JsonParser.parseString(json).asJsonObject.get(claim)
        if (value == null || !value.isJsonArray) return emptyList()
        value.asJsonArray.mapNotNull { el ->
            if (el.isJsonPrimitive && el.asJsonPrimitive.isString) el.asString.takeIf { it.isNotBlank() } else null
        }
    } catch (e: Exception) {
        emptyList()
    }
}

/**
 * Přečte booleovský claim z payloadu JWT (bez ověření podpisu).
 * Slouží jen k rozhodnutí, co zobrazit v UI — oprávnění vždy ověřuje server.
 * @return hodnota claimu, nebo false pro chybějící claim či nečitelný token.
 */
internal fun jwtBooleanClaim(token: String?, claim: String): Boolean {
    val payload = token?.split('.')?.getOrNull(1) ?: return false
    return try {
        val json = String(java.util.Base64.getUrlDecoder().decode(payload), Charsets.UTF_8)
        val value = JsonParser.parseString(json).asJsonObject.get(claim)
        value != null && value.isJsonPrimitive && value.asJsonPrimitive.isBoolean && value.asBoolean
    } catch (e: Exception) {
        false
    }
}

/** Úložiště tokenů a adresy serveru nad SharedPreferences (produkčně šifrovanými). */
internal class TokenStore(private val prefs: SharedPreferences) {
    fun token(): String? = prefs.getString(KEY_TOKEN, null)
    fun refreshToken(): String? = prefs.getString(KEY_REFRESH, null)
    fun userId(): Long? = prefs.getLong(KEY_USER_ID, -1).takeIf { it >= 0 }
    fun isLoggedIn(): Boolean = !token().isNullOrBlank()
    /** Role z access tokenu (`roles` pole); backend už `admin` boolean claim neposílá. */
    fun isAdmin(): Boolean = jwtStringListClaim(token(), "roles").isNotEmpty()

    fun saveAuth(userId: Long, token: String, refreshToken: String) {
        prefs.edit()
            .putLong(KEY_USER_ID, userId)
            .putString(KEY_TOKEN, token)
            .putString(KEY_REFRESH, refreshToken)
            .apply()
    }

    fun saveTokens(token: String, refreshToken: String) {
        prefs.edit().putString(KEY_TOKEN, token).putString(KEY_REFRESH, refreshToken).apply()
    }

    fun clear() {
        prefs.edit().remove(KEY_USER_ID).remove(KEY_TOKEN).remove(KEY_REFRESH).apply()
    }

    fun baseUrl(): String = prefs.getString(KEY_BASE, DEFAULT_BASE) ?: DEFAULT_BASE

    fun setBaseUrl(url: String?) {
        val validated = validateServerUrl(url, allowCleartext = cz.bazar.android.BuildConfig.DEBUG)
        if (validated != null) {
            prefs.edit().putString(KEY_BASE, validated).apply()
        }
        // neplatná/povolením zakázaná adresa se tiše odmítne (volající vidí původní baseUrl)
    }

    companion object {
        const val DEFAULT_BASE = "http://10.0.2.2:8081"
        const val KEY_BASE = "api_base"
        const val KEY_TOKEN = "token"
        const val KEY_REFRESH = "refresh"
        const val KEY_USER_ID = "user_id"
    }
}

/**
 * Obnoví access token při 401 — jednou, single-flight přes zámek.
 * Po úspěšném obnovení serverem rotovaný refresh token uloží; při zamítnutí
 * obnovy relaci vyčistí. Síťová chyba tokeny nemaže (může jít o přechodnou poruchu).
 */
internal class TokenAuthenticator(
    private val store: TokenStore,
    private val baseUrl: String,
    private val refreshClient: OkHttpClient = OkHttpClient(),
) : Authenticator {
    @Synchronized
    override fun authenticate(route: Route?, response: Response): Request? {
        val requestToken = response.request.header("Authorization")?.removePrefix("Bearer ")
        val current = store.token()
        if (!current.isNullOrBlank() && current != requestToken) {
            // Paralelní požadavek už token obnovil — znovu použít stačí nový.
            return response.request.newBuilder().header("Authorization", "Bearer $current").build()
        }
        if (response.priorResponse != null) return null // už retryováno jednou
        val refresh = store.refreshToken() ?: return null
        return refreshAndRetry(response.request, refresh)
    }

    private fun refreshAndRetry(original: Request, refreshToken: String): Request? {
        val body = JsonObject().apply { addProperty("refreshToken", refreshToken) }.toString()
        val req = Request.Builder()
            .url(baseUrl.trimEnd('/') + "/auth/refresh")
            .header("Content-Type", "application/json")
            .post(body.toRequestBody("application/json".toMediaTypeOrNull()))
            .build()
        return try {
            refreshClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    store.clear()
                    return null
                }
                val json = JsonParser.parseString(resp.body?.string() ?: return null).asJsonObject
                val newAccess = json.get("token")?.asString?.takeIf { it.isNotBlank() }
                if (newAccess == null) {
                    store.clear()
                    return null
                }
                val newRefresh = json.get("refreshToken")?.asString?.takeIf { it.isNotBlank() } ?: refreshToken
                store.saveTokens(newAccess, newRefresh)
                original.newBuilder().header("Authorization", "Bearer $newAccess").build()
            }
        } catch (e: IOException) {
            null // přechodná síťová chyba — relaci necháváme
        } catch (e: Exception) {
            null
        }
    }
}

/**
 * Retrofit klient a úložiště tokenů — singleton (jeden OkHttp/Retrofit pro celou
 * aplikaci; dřív se vytvářel nový při každé obrazovce). Obdoba webového `src/api.ts`.
 */
class BazarClient internal constructor(
    private val store: TokenStore,
    baseUrl: String,
) {
    private val authenticator = TokenAuthenticator(store, baseUrl)
    private val api: BazarApi = Retrofit.Builder()
        .baseUrl(baseUrl.let { if (it.endsWith("/")) it else "$it/" })
        .client(
            OkHttpClient.Builder()
                .addInterceptor(AuthInterceptor(store))
                .authenticator(authenticator)
                .build(),
        )
        .addConverterFactory(GsonConverterFactory.create())
        .build()
        .create(BazarApi::class.java)

    fun api(): BazarApi = api

    fun baseUrl(): String = store.baseUrl()

    /** Změna adresy serveru zneplatní dosavadního singletona (další get() postaví nového). */
    fun setBaseUrl(url: String?) {
        store.setBaseUrl(url)
        instance = null
    }

    fun token(): String? = store.token()
    fun refreshToken(): String? = store.refreshToken()
    fun userId(): Long? = store.userId()
    fun saveAuth(userId: Long, token: String, refreshToken: String) = store.saveAuth(userId, token, refreshToken)
    fun clearAuth() = store.clear()
    fun isLoggedIn(): Boolean = store.isLoggedIn()
    fun isAdmin(): Boolean = store.isAdmin()

    /** Přidá `Authorization: Bearer …` ke každému požadavku s uloženým tokenem. */
    private class AuthInterceptor(private val store: TokenStore) : okhttp3.Interceptor {
        @Throws(IOException::class)
        override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
            val token = store.token()
            val request: Request = chain.request()
            if (token.isNullOrBlank()) return chain.proceed(request)
            return chain.proceed(
                request.newBuilder().header("Authorization", "Bearer $token").build(),
            )
        }
    }

    companion object {
        @Volatile
        private var instance: BazarClient? = null

        /** Jediná instance pro celou aplikaci (nová po změně adresy serveru). */
        fun get(context: Context): BazarClient =
            instance ?: synchronized(this) {
                instance ?: run {
                    val store = TokenStore(securePrefs(context.applicationContext))
                    BazarClient(store, store.baseUrl()).also { instance = it }
                }
            }

        /** Šifrované úložiště tokenů (AES256-GCM master klíč v KeyStore); fallback na obyčejné prefs. */
        private fun securePrefs(context: Context): SharedPreferences {
            return try {
                val masterKey = MasterKey.Builder(context)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build()
                EncryptedSharedPreferences.create(
                    context,
                    "bazar-prefs",
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                )
            } catch (e: Exception) {
                context.applicationContext.getSharedPreferences("bazar-prefs", Context.MODE_PRIVATE)
            }
        }

        internal fun resetForTest() {
            instance = null
        }
    }
}