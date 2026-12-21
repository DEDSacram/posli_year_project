package cz.bazar.android.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.Base64

/**
 * Úložiště relace: role admina z uloženého tokenu (řídí viditelnost Administrace)
 * a adresa serveru (neplatnou adresu nesmí uložit).
 */
class TokenStoreTest {

    private lateinit var store: TokenStore

    @Before
    fun setUp() {
        store = TokenStore(FakeSharedPreferences())
    }

    private fun jwt(admin: Boolean): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val header = enc.encodeToString("""{"alg":"HS256"}""".toByteArray())
        val payload = enc.encodeToString("""{"sub":"1","admin":$admin}""".toByteArray())
        return "$header.$payload.signature"
    }

    @Test
    fun `admin flag follows stored access token`() {
        assertFalse(store.isAdmin())

        store.saveAuth(1L, jwt(admin = false), "r1")
        assertFalse(store.isAdmin())

        // Obnova tokenu (např. po povýšení na admina) se projeví hned.
        store.saveTokens(jwt(admin = true), "r2")
        assertTrue(store.isAdmin())
    }

    @Test
    fun `logout clears admin flag`() {
        store.saveAuth(1L, jwt(admin = true), "r1")
        store.clear()

        assertFalse(store.isAdmin())
        assertFalse(store.isLoggedIn())
    }

    @Test
    fun `valid https server address is stored normalized`() {
        store.setBaseUrl("https://bazar.example.cz/")

        assertEquals("https://bazar.example.cz", store.baseUrl())
    }

    @Test
    fun `invalid server address keeps previous one`() {
        val before = store.baseUrl()

        store.setBaseUrl("ftp://bazar.example.cz")
        store.setBaseUrl("")
        store.setBaseUrl(null)

        assertEquals(before, store.baseUrl())
    }
}