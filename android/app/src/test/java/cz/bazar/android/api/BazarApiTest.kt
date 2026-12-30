package cz.bazar.android.api

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.Retrofit
import retrofit2.converter.gson.GsonConverterFactory
import java.net.URLDecoder

/**
 * Smoke test rozhraní proti REST API: ověřuje cesty, metody a parsování odpovědi
 * na skutečné tvare JSON, které vrací backend. Běží proti MockWebServeru, takže
 * nepotřebuje síť ani emulátor.
 */
class BazarApiTest {

    private lateinit var server: MockWebServer
    private lateinit var api: BazarApi

    @Before
    fun setUp() {
        server = MockWebServer().apply { start() }
        api = Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(GsonConverterFactory.create())
            .build()
            .create(BazarApi::class.java)
    }

    @After
    fun tearDown() {
        server.shutdown()
    }

    private fun enqueue(body: String, code: Int = 200) {
        server.enqueue(
            MockResponse()
                .setResponseCode(code)
                .setHeader("Content-Type", "application/json")
                .setBody(body),
        )
    }

    /** Vykoná požadavek, ověří 2xx a vrátí tělo jako JSON objekt. */
    private fun call(execute: () -> retrofit2.Response<JsonObject>): JsonObject {
        val response = execute()
        assertTrue("HTTP ${response.code()}", response.isSuccessful)
        val raw = response.body()?.toString() ?: error("Úspěšná odpověď bez těla")
        return JsonParser.parseString(raw).asJsonObject
    }

    @Test
    fun `login posts to auth login`() {
        enqueue("""{"id":7,"token":"t","refreshToken":"r"}""")

        val body = call { api.login(mapOf("email" to "a@b.cz", "password" to "x")).execute() }

        assertEquals(7, body.get("id").asInt)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/auth/login", request.path)
    }

    @Test
    fun `reserve posts to reservations and returns created flag`() {
        enqueue("""{"id":12,"listingId":1,"status":"pending","created":true}""")

        val body = call { api.reserve(mapOf("listingId" to 1)).execute() }

        assertEquals("pending", body.get("status").asString)
        assertTrue(body.get("created").asBoolean)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/reservations", request.path)
    }

    @Test
    fun `reservation lifecycle endpoints use reservations subresources`() {
        enqueue("""{"id":12,"status":"confirmed"}""")
        call { api.confirmReservation(12).execute() }
        assertEquals("/reservations/12/confirm", server.takeRequest().path)

        enqueue("""{"id":12,"status":"cancelled"}""")
        call { api.cancelReservation(12).execute() }
        assertEquals("/reservations/12/cancel", server.takeRequest().path)

        enqueue("""{"id":77,"status":"completed"}""")
        call { api.completeReservation(12).execute() }
        assertEquals("/reservations/12/complete", server.takeRequest().path)
    }

    @Test
    fun `my reservations uses reservations mine endpoint`() {
        enqueue("""{"data":[],"nextCursor":null}""")

        call { api.myReservations("seller").execute() }

        val url = server.takeRequest().requestUrl
        assertEquals("/reservations/mine", url?.encodedPath)
        assertEquals("seller", url?.queryParameter("role"))
    }

    @Test
    fun `withdrawal posts to transactions id withdraw`() {
        enqueue("""{"id":9,"status":"withdrawn"}""")

        val body = call { api.withdraw(9, mapOf("reason" to "vada")).execute() }

        assertEquals("withdrawn", body.get("status").asString)
        assertEquals("/transactions/9/withdraw", server.takeRequest().path)
    }

    @Test
    fun `withdrawal rights are read from dedicated endpoint`() {
        enqueue("""{"applies":true,"eligible":true,"days":14}""")

        val body = call { api.withdrawalRights(9).execute() }

        assertTrue(body.get("eligible").asBoolean)
        assertEquals("/transactions/9/withdrawal-rights", server.takeRequest().path)
    }

    @Test
    fun `notifications endpoint is parsed`() {
        enqueue(
            """
            {"data":[{"id":3,"type":"price_drop","listingId":11,"title":"Zlevnění",
            "oldPriceCzk":5000,"newPriceCzk":3000,"read":false}],"nextCursor":null}
            """.trimIndent(),
        )

        val body = call { api.notifications(null).execute() }
        val first = body.getAsJsonArray("data")[0].asJsonObject

        assertEquals("price_drop", first.get("type").asString)
        assertEquals(11, first.get("listingId").asInt)
        assertEquals(5000, first.get("oldPriceCzk").asInt)
        assertTrue(!first.get("read").asBoolean)
        assertEquals("/notifications", server.takeRequest().path)
    }

    @Test
    fun `dispute posts reason to reviews id dispute`() {
        enqueue("""{"id":2,"status":"open"}""")

        val body = call { api.disputeReview(5, mapOf("reason" to "zkreslená")).execute() }

        assertEquals("open", body.get("status").asString)
        val request = server.takeRequest()
        assertEquals("/reviews/5/dispute", request.path)
        assertTrue(request.body.readUtf8().contains("zkreslen"))
    }

    @Test
    fun `verification approval uses approve subresource`() {
        enqueue("""{"status":"verified","verified":true}""")

        val body = call { api.approveVerification(42, mapOf("note" to "ok")).execute() }

        assertEquals("verified", body.get("status").asString)
        assertEquals("/admin/verifications/42/approve", server.takeRequest().path)
    }

    @Test
    fun `search sends query parameters`() {
        enqueue("""{"data":[],"nextCursor":null}""")

        call {
            api.search(mapOf("q" to "kůň", "radiusKm" to "25", "limit" to "20")).execute()
        }

        val path = URLDecoder.decode(server.takeRequest().path.orEmpty(), "UTF-8")
        assertTrue(path.contains("q=kůň"))
        assertTrue(path.contains("radiusKm=25"))
    }

    @Test
    fun `feed passes cursor as query`() {
        enqueue("""{"data":[],"nextCursor":null}""")

        call { api.feed(42L, 20).execute() }

        val request: RecordedRequest = server.takeRequest()
        assertEquals("/listings/feed", request.requestUrl?.encodedPath)
        assertEquals("42", request.requestUrl?.queryParameter("cursor"))
    }

    @Test
    fun `error responses are not treated as success`() {
        enqueue("""{"code":"TRADER_PROFILE_INCOMPLETE","messageCs":"Obchodník musí mít IČO…"}""", 422)

        val response = api.reserve(mapOf("listingId" to 1)).execute()

        assertEquals(422, response.code())
        val error = JsonParser.parseString(response.errorBody()!!.string()).asJsonObject
        assertEquals("TRADER_PROFILE_INCOMPLETE", error.get("code").asString)
    }

    @Test
    fun `blocked account returns forbidden`() {
        enqueue("""{"code":"ACCOUNT_BLOCKED","messageCs":"Účet byl zablokován administrátorem."}""", 403)

        val response = api.myTransactions("all").execute()

        assertEquals(403, response.code())
    }

    @Test
    fun `every endpoint passes Retrofit validation`() {
        // validateEagerly zkontroluje všechny metody hned — wildcard v typu těla
        // (Map<String, Any> bez @JvmSuppressWildcards) by tu spadl výjimkou.
        Retrofit.Builder()
            .baseUrl(server.url("/"))
            .addConverterFactory(GsonConverterFactory.create())
            .validateEagerly(true)
            .build()
            .create(BazarApi::class.java)
    }

    @Test
    fun `my seller info uses dedicated endpoint`() {
        enqueue("""{"sellerType":"private","hasProfile":true,"fullName":"Jan Prodejce"}""")

        val body = call { api.mySellerInfo().execute() }

        assertEquals("Jan Prodejce", body.get("fullName").asString)
        assertEquals("/users/me/seller-info", server.takeRequest().path)
    }

    @Test
    fun `my listings passes cursor and limit`() {
        enqueue("""{"data":[],"nextCursor":null}""")

        call { api.myListings("12", 50).execute() }

        val url = server.takeRequest().requestUrl
        assertEquals("/listings/mine", url?.encodedPath)
        assertEquals("12", url?.queryParameter("cursor"))
        assertEquals("50", url?.queryParameter("limit"))
    }

    @Test
    fun `create listing posts JSON body with location`() {
        enqueue("""{"id":42,"title":"Kolo"}""", code = 201)

        val body = call {
            api.createListing(
                mapOf(
                    "title" to "Kolo",
                    "description" to "Horské kolo",
                    "priceCzk" to java.math.BigDecimal("1500.50"),
                    "category" to "sport",
                    "condition" to "Dobrý",
                    "city" to "Praha",
                    "lat" to 50.0755,
                    "lon" to 14.4378,
                ),
            ).execute()
        }

        assertEquals(42, body.get("id").asInt)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/listings", request.path)
        val sent = JsonParser.parseString(request.body.readUtf8()).asJsonObject
        assertEquals("Kolo", sent.get("title").asString)
        assertEquals(java.math.BigDecimal("1500.50"), sent.get("priceCzk").asBigDecimal)
        assertEquals(50.0755, sent.get("lat").asDouble, 1e-9)
    }

    @Test
    fun `update listing puts JSON body to listings id`() {
        enqueue("""{"id":42,"priceCzk":1200}""")

        call {
            api.updateListing(
                42,
                mapOf("priceCzk" to java.math.BigDecimal("1200.50"), "city" to "Brno"),
            ).execute()
        }

        val request = server.takeRequest()
        assertEquals("PUT", request.method)
        assertEquals("/listings/42", request.path)
        val sent = JsonParser.parseString(request.body.readUtf8()).asJsonObject
        assertEquals(java.math.BigDecimal("1200.50"), sent.get("priceCzk").asBigDecimal)
        assertEquals("Brno", sent.get("city").asString)
    }

    // ---------- chat, upozornění, geo a fotky (novější obrazovky) ----------

    @Test
    fun `conversation summary is read for polling and badges`() {
        enqueue(
            """
            {"data":[{"conversationId":3,"listingId":11,"listingTitle":"Kolo","otherUserId":9,
            "otherDisplayName":"Eva","lastMessage":{"id":40,"senderId":9,"bodyText":"Platí"}}]}
            """.trimIndent(),
        )

        val body = call { api.conversationSummary().execute() }
        val first = body.getAsJsonArray("data")[0].asJsonObject

        assertEquals("Kolo", first.get("listingTitle").asString)
        assertEquals(40, first.getAsJsonObject("lastMessage").get("id").asInt)
        assertEquals("/chat/conversations/summary", server.takeRequest().path)
    }

    @Test
    fun `chat message posts conversation and text`() {
        enqueue("""{"id":41,"conversationId":3,"senderId":1,"bodyText":"Dobrý den"}""")

        call { api.message(mapOf("conversationId" to 3L, "bodyText" to "Dobrý den")).execute() }

        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/chat/messages", request.path)
        val sent = JsonParser.parseString(request.body.readUtf8()).asJsonObject
        assertEquals(3, sent.get("conversationId").asInt)
        assertEquals("Dobrý den", sent.get("bodyText").asString)
    }

    @Test
    fun `unread notification count is parsed`() {
        enqueue("""{"unread":2}""")

        val body = call { api.unreadCount().execute() }

        assertEquals(2, body.get("unread").asInt)
        assertEquals("/notifications/unread-count", server.takeRequest().path)
    }

    @Test
    fun `reverse geocode sends coordinates as query`() {
        enqueue("""{"city":"Praha","zip":"11000","lat":50.08,"lon":14.42}""")

        val body = call { api.reverseGeocode(50.08, 14.42).execute() }

        assertEquals("Praha", body.get("city").asString)
        val url = server.takeRequest().requestUrl
        assertEquals("/geo/reverse", url?.encodedPath)
        assertEquals("50.08", url?.queryParameter("lat"))
        assertEquals("14.42", url?.queryParameter("lon"))
    }

    @Test
    fun `listing photo is uploaded as multipart file`() {
        enqueue("""{"id":5,"mime":"image/jpeg","sortOrder":0}""", code = 201)
        val part = MultipartBody.Part.createFormData(
            "file",
            "photo",
            byteArrayOf(0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte()).toRequestBody("image/jpeg".toMediaType()),
        )

        val body = call { api.addImage(42, part).execute() }

        assertEquals(5, body.get("id").asInt)
        val request = server.takeRequest()
        assertEquals("POST", request.method)
        assertEquals("/listings/42/images", request.path)
        assertTrue(request.getHeader("Content-Type").orEmpty().startsWith("multipart/form-data"))
        assertTrue(request.body.readUtf8().contains("name=\"file\""))
    }

    @Test
    fun `listing photo is deleted by id`() {
        enqueue("""{"status":"deleted"}""")

        call { api.deleteImage(42, 5).execute() }

        val request = server.takeRequest()
        assertEquals("DELETE", request.method)
        assertEquals("/listings/42/images/5", request.path)
    }

    @Test
    fun `interest count is read from interestCount`() {
        // Tvar odpovědi ChatService.interest — detail z něj čte jen `interestCount`.
        enqueue("""{"listingId":42,"interestCount":3}""")

        val body = call { api.interest(42).execute() }

        assertEquals(3, body.get("interestCount").asInt)
        val url = server.takeRequest().requestUrl
        assertEquals("/chat/interest", url?.encodedPath)
        assertEquals("42", url?.queryParameter("listingId"))
    }
}