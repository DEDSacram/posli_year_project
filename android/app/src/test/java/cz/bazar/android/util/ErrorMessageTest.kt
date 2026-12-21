package cz.bazar.android.util

import com.google.gson.JsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Test
import retrofit2.Response

/**
 * Chybová hláška pro uživatele (toast) z odpovědi serveru `{code, messageCs}`.
 * Když server českou hlášku nepošle, ukáže se záložní text s HTTP stavem —
 * nikdy prázdný toast ani výjimka.
 */
class ErrorMessageTest {

    private fun error(code: Int, body: String, type: String = "application/json"): Response<JsonObject> =
        Response.error(code, body.toResponseBody(type.toMediaType()))

    @Test
    fun `czech message from server is shown`() {
        val response = error(422, """{"code":"DAC7_PROFILE_REQUIRED","messageCs":"Doplňte daňový profil."}""")

        assertEquals("Doplňte daňový profil.", J.errMsg(response, "Publikace selhala"))
    }

    @Test
    fun `missing or empty czech message falls back with status code`() {
        assertEquals(
            "Publikace selhala (400)",
            J.errMsg(error(400, """{"code":"INVALID_GEO"}"""), "Publikace selhala"),
        )
        assertEquals(
            "Publikace selhala (400)",
            J.errMsg(error(400, """{"code":"INVALID_GEO","messageCs":""}"""), "Publikace selhala"),
        )
    }

    @Test
    fun `non json or unexpected body falls back`() {
        assertEquals(
            "Uložení selhalo (502)",
            J.errMsg(error(502, "<html>Bad Gateway</html>", "text/html"), "Uložení selhalo"),
        )
        assertEquals("Uložení selhalo (500)", J.errMsg(error(500, "[1,2]"), "Uložení selhalo"))
        assertEquals("Uložení selhalo (500)", J.errMsg(error(500, ""), "Uložení selhalo"))
    }
}