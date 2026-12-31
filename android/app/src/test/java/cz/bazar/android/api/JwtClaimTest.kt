package cz.bazar.android.api

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

/** Čtení claimu `admin` z access tokenu — řídí jen viditelnost administrace v UI. */
class JwtClaimTest {

    private fun jwt(payload: String): String {
        val enc = Base64.getUrlEncoder().withoutPadding()
        val header = enc.encodeToString("""{"alg":"HS256"}""".toByteArray())
        return "$header.${enc.encodeToString(payload.toByteArray())}.signature"
    }

    @Test
    fun adminClaimTrue() {
        assertTrue(jwtBooleanClaim(jwt("""{"sub":"1","admin":true}"""), "admin"))
    }

    @Test
    fun adminClaimFalseOrMissing() {
        assertFalse(jwtBooleanClaim(jwt("""{"sub":"1","admin":false}"""), "admin"))
        assertFalse(jwtBooleanClaim(jwt("""{"sub":"1"}"""), "admin"))
    }

    @Test
    fun rolesClaimParsesOnlyNonEmptyStrings() {
        assertEquals(
            listOf("ADMIN", "SUPPORT"),
            jwtStringListClaim(jwt("""{"sub":"1","roles":["ADMIN","SUPPORT"]}"""), "roles"),
        )
        assertEquals(emptyList<String>(), jwtStringListClaim(jwt("""{"sub":"1","roles":[]}"""), "roles"))
        assertEquals(emptyList<String>(), jwtStringListClaim(jwt("""{"sub":"1","roles":"ADMIN"}"""), "roles"))
        assertEquals(emptyList<String>(), jwtStringListClaim(jwt("""{"sub":"1","roles":[1,""]}"""), "roles"))
        assertEquals(emptyList<String>(), jwtStringListClaim(jwt("""{"sub":"1"}"""), "roles"))
        assertEquals(emptyList<String>(), jwtStringListClaim(null, "roles"))
        assertEquals(emptyList<String>(), jwtStringListClaim("not-a-jwt", "roles"))
    }

    @Test
    fun malformedTokensAreNotAdmin() {
        assertFalse(jwtBooleanClaim(null, "admin"))
        assertFalse(jwtBooleanClaim("", "admin"))
        assertFalse(jwtBooleanClaim("not-a-jwt", "admin"))
        assertFalse(jwtBooleanClaim("a.###.c", "admin"))
        assertFalse(jwtBooleanClaim(jwt("""{"admin":"true"}"""), "admin"))
    }
}