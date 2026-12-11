package cz.bazar.android.api

import android.content.SharedPreferences
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/** Minimální in-memory SharedPreferences pro JVM testy. */
class FakeSharedPreferences : SharedPreferences {
    private val map = mutableMapOf<String, Any?>()
    override fun getAll(): MutableMap<String, *> = HashMap(map)
    override fun getString(key: String, defValue: String?): String? = map[key] as? String ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        @Suppress("UNCHECKED_CAST") (map[key] as? MutableSet<String>) ?: defValues
    override fun getInt(key: String, defValue: Int): Int = map[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long): Long = map[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float): Float = map[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean): Boolean = map[key] as? Boolean ?: defValue
    override fun contains(key: String): Boolean = map.containsKey(key)
    override fun edit(): SharedPreferences.Editor = FakeEditor()
    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) { }
    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) { }

    inner class FakeEditor : SharedPreferences.Editor {
        private val puts = mutableMapOf<String, Any?>()
        private val removes = mutableSetOf<String>()
        private var clearAll = false
        override fun putString(key: String, value: String?) = apply { puts[key] = value }
        override fun putStringSet(key: String, values: MutableSet<String>?) = apply { puts[key] = values }
        override fun putInt(key: String, value: Int) = apply { puts[key] = value }
        override fun putLong(key: String, value: Long) = apply { puts[key] = value }
        override fun putFloat(key: String, value: Float) = apply { puts[key] = value }
        override fun putBoolean(key: String, value: Boolean) = apply { puts[key] = value }
        override fun remove(key: String) = apply { removes += key }
        override fun clear() = apply { clearAll = true }
        override fun commit(): Boolean { applyChanges(); return true }
        override fun apply() { applyChanges() }
        private fun applyChanges() {
            if (clearAll) map.clear()
            removes.forEach { map.remove(it) }
            map.putAll(puts)
        }
    }
}

/** Obnova tokenu při 401: single-flight, rotace, čištění při zamítnutí. */
class BazarClientTest {
    private lateinit var server: MockWebServer
    private lateinit var store: TokenStore

    @Before
    fun setUp() {
        server = MockWebServer()
        server.start()
        store = TokenStore(FakeSharedPreferences())
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun unauthorized(token: String): Response =
        Response.Builder()
            .request(Request.Builder().url(server.url("/listings/feed")).header("Authorization", "Bearer $token").build())
            .protocol(Protocol.HTTP_1_1)
            .code(401)
            .message("Unauthorized")
            .build()

    private fun authenticator() = TokenAuthenticator(store, server.url("/").toString())

    @Test
    fun refreshSucceedsAndRetriesWithNewToken() {
        store.saveAuth(7L, "old-access", "refresh-1")
        server.enqueue(MockResponse().apply {
            setResponseCode(200)
            setBody("""{"token":"new-access","refreshToken":"refresh-2"}""")
            setHeader("Content-Type", "application/json")
        })

        val retry = authenticator().authenticate(null, unauthorized("old-access"))

        assertEquals("Bearer new-access", retry?.header("Authorization"))
        assertEquals("new-access", store.token())
        assertEquals("refresh-2", store.refreshToken())
        assertEquals("/auth/refresh", server.takeRequest().path)
    }

    @Test
    fun alreadyRefreshedTokenIsUsedWithoutSecondRefreshCall() {
        store.saveAuth(7L, "fresh-access", "refresh-2")

        val retry = authenticator().authenticate(null, unauthorized("stale-access"))

        assertEquals("Bearer fresh-access", retry?.header("Authorization"))
        assertEquals(0, server.requestCount)
    }

    @Test
    fun rejectedRefreshClearsAuth() {
        store.saveAuth(7L, "old-access", "dead-refresh")
        server.enqueue(MockResponse().apply { setResponseCode(401) })

        val retry = authenticator().authenticate(null, unauthorized("old-access"))

        assertNull(retry)
        assertTrue(store.token() == null && store.refreshToken() == null)
    }

    @Test
    fun tokenStoreRoundTrip() {
        store.saveAuth(3L, "a", "r")
        assertEquals(3L, store.userId())
        assertTrue(store.isLoggedIn())
        store.clear()
        assertNull(store.token())
        assertTrue(!store.isLoggedIn())
    }
}
