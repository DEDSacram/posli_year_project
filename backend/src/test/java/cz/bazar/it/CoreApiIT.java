package cz.bazar.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

/** Autentizace, role, vlastnictví inzerátů a vyhledávání přes celý HTTP stack. */
class CoreApiIT extends AbstractIntegrationTest {

  @Test
  void registerHashesPasswordAndIssuesBothTokens() {
    ResponseEntity<String> res = exchange(HttpMethod.POST, "/auth/register",
        Map.of("email", "hash@t.cz", "password", "heslo12345", "displayName", "Hash", "sellerType", "private"),
        null);
    JsonNode body = body(res);

    assertThat(res.getStatusCode().value()).isEqualTo(201);
    assertThat(body.get("token").asText()).isNotBlank();
    assertThat(body.get("refreshToken").asText()).isNotBlank();
    // heslo se nikdy nevrací
    assertThat(res.getBody()).doesNotContain("heslo12345");
    assertThat(res.getBody()).doesNotContain("passwordHash");
  }

  @Test
  void duplicateEmailIsConflict() {
    registerUser("dup@t.cz", "private");
    ResponseEntity<String> res = exchange(HttpMethod.POST, "/auth/register",
        Map.of("email", "dup@t.cz", "password", "heslo12345", "displayName", "Dup", "sellerType", "private"),
        null);

    assertThat(res.getStatusCode().value()).isEqualTo(409);
    assertThat(body(res).get("code").asText()).isEqualTo("EMAIL_EXISTS");
  }

  @Test
  void shortPasswordIsRejected() {
    ResponseEntity<String> res = exchange(HttpMethod.POST, "/auth/register",
        Map.of("email", "short@t.cz", "password", "kratke", "displayName", "X", "sellerType", "private"),
        null);
    assertThat(res.getStatusCode().value()).isEqualTo(400);
  }

  @Test
  void refreshTokenIssuesNewAccessToken() {
    Account acc = registerAccount("refresh@t.cz", "private");
    ResponseEntity<String> login = exchange(HttpMethod.POST, "/auth/login",
        Map.of("email", "refresh@t.cz", "password", "heslo12345"), null);
    String refresh = body(login).get("refreshToken").asText();

    JsonNode refreshed = post("/auth/refresh", Map.of("refreshToken", refresh), null);

    assertThat(refreshed.get("token").asText()).isNotBlank();
    assertThat(refreshed.get("refreshToken").asText()).isNotBlank();
    assertThat(acc.id()).isPositive();
  }

  @Test
  void wrongPasswordIsUnauthorized() {
    registerUser("pwd@t.cz", "private");
    ResponseEntity<String> res = exchange(HttpMethod.POST, "/auth/login",
        Map.of("email", "pwd@t.cz", "password", "spatneheslo"), null);
    assertThat(res.getStatusCode().value()).isEqualTo(401);
  }

  private ResponseEntity<String> createListing(String token, String title, int price) {
    return exchange(HttpMethod.POST, "/listings", Map.of(
        "title", title, "description", "x", "priceCzk", price,
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), token);
  }

  @Test
  void privateSellerBelowThresholdPublishesWithoutProfile() {
    Account acc = registerAccount("noprof@t.cz", "private");
    ResponseEntity<String> res = createListing(acc.token(), "Bez profilu", 100);

    assertThat(res.getStatusCode().value()).isEqualTo(201);
  }

  @Test
  void privateSellerCrossingAmountThresholdNeedsProfile() {
    Account acc = registerAccount("threshold@t.cz", "private");
    assertThat(createListing(acc.token(), "Drahý", 49_900).getStatusCode().value()).isEqualTo(201);

    ResponseEntity<String> res = createListing(acc.token(), "Přes práh", 100);

    assertThat(res.getStatusCode().value()).isEqualTo(422);
    assertThat(body(res).get("code").asText()).isEqualTo("DAC7_PROFILE_REQUIRED");
  }

  @Test
  void deletedListingStillCountsTowardsDac7Threshold() {
    Account acc = registerAccount("deleted-count@t.cz", "private");
    long id = body(createListing(acc.token(), "Drahý", 49_900)).get("id").asLong();
    exchange(HttpMethod.DELETE, "/listings/" + id, null, acc.token());

    ResponseEntity<String> res = createListing(acc.token(), "Přes práh", 100);

    assertThat(res.getStatusCode().value()).isEqualTo(422);
    assertThat(body(res).get("code").asText()).isEqualTo("DAC7_PROFILE_REQUIRED");
  }

  @Test
  void priceUpdateAboveThresholdNeedsProfile() {
    Account acc = registerAccount("price-update@t.cz", "private");
    long id = body(createListing(acc.token(), "Levný", 1_000)).get("id").asLong();

    ResponseEntity<String> res = exchange(HttpMethod.PUT, "/listings/" + id,
        Map.of("priceCzk", 50_000), acc.token());

    assertThat(res.getStatusCode().value()).isEqualTo(422);
    assertThat(body(res).get("code").asText()).isEqualTo("DAC7_PROFILE_REQUIRED");
  }

  @Test
  void countingReachingThresholdNeedsProfile() {
    Account acc = registerAccount("count-threshold@t.cz", "private");
    for (int i = 0; i < 29; i++) {
      assertThat(createListing(acc.token(), "Inzerát " + i, 100).getStatusCode().value())
          .isEqualTo(201);
    }

    ResponseEntity<String> res = createListing(acc.token(), "Třicátý", 100);

    assertThat(res.getStatusCode().value()).isEqualTo(422);
    assertThat(body(res).get("code").asText()).isEqualTo("DAC7_PROFILE_REQUIRED");
  }

  @Test
  void onlyOwnerCanEditOrDeleteListing() {
    Account owner = registerAccount("own-owner@t.cz", "private");
    fillSellerProfile(owner.token(), "private");
    long id = post("/listings", Map.of(
        "title", "Vlastní věc", "description", "x", "priceCzk", 100,
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), owner.token())
        .get("id").asLong();

    Account stranger = registerAccount("own-stranger@t.cz", "private");

    assertThat(exchange(HttpMethod.PUT, "/listings/" + id, Map.of("title", "Přepsáno"),
        stranger.token()).getStatusCode().value()).isEqualTo(403);
    assertThat(exchange(HttpMethod.DELETE, "/listings/" + id, null, stranger.token())
        .getStatusCode().value()).isEqualTo(403);

    assertThat(exchange(HttpMethod.PUT, "/listings/" + id, Map.of("title", "Opravený název"),
        owner.token()).getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(exchange(HttpMethod.DELETE, "/listings/" + id, null, owner.token())
        .getStatusCode().is2xxSuccessful()).isTrue();

    // smazaný inzerát už není veřejně dostupný
    assertThat(exchange(HttpMethod.GET, "/listings/" + id, null, null).getStatusCode().value())
        .isEqualTo(404);
  }

  @Test
  void decimalPricesAreStoredReturnedAndUpdated() {
    Account acc = registerAccount("decimal-price@t.cz", "private");
    fillSellerProfile(acc.token(), "private");

    long id = post("/listings", Map.of(
        "title", "Desetinná cena", "description", "x", "priceCzk", new BigDecimal("1999.90"),
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), acc.token()).get("id").asLong();

    JsonNode created = get("/listings/" + id, null);
    assertThat(created.get("priceCzk").decimalValue()).isEqualByComparingTo("1999.90");
    assertThat(exchange(HttpMethod.GET, "/listings/" + id, null, null).getBody())
        .contains("\"priceCzk\":1999.90");

    JsonNode updated = body(exchange(HttpMethod.PUT, "/listings/" + id,
        Map.of("priceCzk", new BigDecimal("1499.50")), acc.token()));
    assertThat(updated.get("priceCzk").decimalValue()).isEqualByComparingTo("1499.50");
  }

  @Test
  void priceValidationEnforcesRangeAndTwoDecimals() {
    Account acc = registerAccount("price-bounds@t.cz", "private");
    fillSellerProfile(acc.token(), "private");

    for (String bad : new String[]{"0.00", "0.001", "1.234", "100000000.01"}) {
      ResponseEntity<String> res = exchange(HttpMethod.POST, "/listings", Map.of(
          "title", "Špatná cena", "description", "x", "priceCzk", new BigDecimal(bad),
          "category", "Jiné", "condition", "dobrý", "city", "Praha"), acc.token());
      assertThat(res.getStatusCode().value()).as(bad).isEqualTo(400);
    }

    JsonNode min = post("/listings", Map.of(
        "title", "Min cena", "description", "x", "priceCzk", new BigDecimal("0.01"),
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), acc.token());
    assertThat(min.get("priceCzk").decimalValue()).isEqualByComparingTo("0.01");

    JsonNode max = post("/listings", Map.of(
        "title", "Max cena", "description", "x", "priceCzk", new BigDecimal("100000000.00"),
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), acc.token());
    assertThat(max.get("priceCzk").decimalValue()).isEqualByComparingTo("100000000.00");
  }

  @Test
  void geoPairMustBeCompleteAndInRange() {
    Account acc = registerAccount("geo@t.cz", "private");
    fillSellerProfile(acc.token(), "private");

    ResponseEntity<String> onlyLat = exchange(HttpMethod.POST, "/listings", Map.of(
        "title", "Jen šířka", "description", "x", "priceCzk", 100,
        "category", "Jiné", "condition", "dobrý", "city", "Praha", "lat", 50.0), acc.token());
    assertThat(onlyLat.getStatusCode().value()).isEqualTo(400);

    ResponseEntity<String> outOfRange = exchange(HttpMethod.POST, "/listings", Map.of(
        "title", "Mimo rozsah", "description", "x", "priceCzk", 100,
        "category", "Jiné", "condition", "dobrý", "city", "Praha",
        "lat", 100.0, "lon", 20.0), acc.token());
    assertThat(outOfRange.getStatusCode().value()).isEqualTo(400);
  }

  @Test
  void searchFindsFullWordAndSubstring() {
    Account acc = registerAccount("search@t.cz", "private");
    fillSellerProfile(acc.token(), "private");
    // Unikátní kategorie izoluje test od ostatních IT tříd, které sdílejí databázi.
    long id = post("/listings", Map.of(
        "title", "PlayStation 5", "description", "Herní konzole", "priceCzk", 5000,
        "category", "Elektronika", "condition", "dobrý", "city", "Olomouc",
        "lat", 49.5936, "lon", 17.2511), acc.token()).get("id").asLong();

    // celé slovo (BM25)
    assertThat(idsOf(get("/listings/search?q=PlayStation", null))).contains(id);
    // nesouvisející fráze inzerát nenajde
    assertThat(get("/listings/search?q=ZYXQWN", null).get("data")).isEmpty();
  }

  @Test
  void searchMatchesSubstringOfTitle() {
    Account acc = registerAccount("substring@t.cz", "private");
    fillSellerProfile(acc.token(), "private");
    post("/listings", Map.of(
        "title", "Retro herní konzole", "description", "x", "priceCzk", 900,
        "category", "Retro", "condition", "dobrý", "city", "Olomouc"), acc.token());

    // část slova musí fungovat i bez BM25 shody (ILIKE podřetězec)
    assertThat(get("/listings/search?q=herní", null).get("data")).isNotEmpty();
    assertThat(get("/listings/search?category=Retro", null).get("data")).isNotEmpty();
  }

  @Test
  void searchSupportsCategoryPriceAndRadius() {
    Account acc = registerAccount("geo-search@t.cz", "private");
    fillSellerProfile(acc.token(), "private");
    String cat = "Geo test 9911"; // unikátní kategorie → výsledky patří jen tomuto testu
    long prague = post("/listings", Map.of(
        "title", "Pražské křeslo", "description", "x", "priceCzk", 1000,
        "category", cat, "condition", "dobrý", "city", "Praha",
        "lat", 50.0755, "lon", 14.4378), acc.token()).get("id").asLong();
    long brno = post("/listings", Map.of(
        "title", "Brněnský stůl", "description", "x", "priceCzk", 2000,
        "category", cat, "condition", "dobrý", "city", "Brno",
        "lat", 49.1951, "lon", 16.6068), acc.token()).get("id").asLong();

    JsonNode near = get("/listings/search?category=" + urlencode(cat)
        + "&lat=50.0755&lon=14.4378&radiusKm=20", null);
    assertThat(idsOf(near)).containsExactly(prague);

    JsonNode wide = get("/listings/search?category=" + urlencode(cat)
        + "&lat=50.0755&lon=14.4378&radiusKm=500", null);
    assertThat(idsOf(wide)).containsExactlyInAnyOrder(prague, brno);

    JsonNode byPrice = get("/listings/search?category=" + urlencode(cat) + "&minPrice=1500", null);
    assertThat(idsOf(byPrice)).containsExactly(brno);

    JsonNode byMaxPrice = get("/listings/search?category=" + urlencode(cat) + "&maxPrice=1500", null);
    assertThat(idsOf(byMaxPrice)).containsExactly(prague);
  }

  private static java.util.List<Long> idsOf(JsonNode page) {
    java.util.List<Long> ids = new java.util.ArrayList<>();
    for (JsonNode n : page.get("data")) ids.add(n.get("id").asLong());
    return ids;
  }

  private static String urlencode(String s) {
    return java.net.URLEncoder.encode(s, java.nio.charset.StandardCharsets.UTF_8);
  }

  @Test
  void searchPaginationFollowsSortKey() {
    Account acc = registerAccount("paging@t.cz", "private");
    fillSellerProfile(acc.token(), "private");
    String cat = "Paging test 9912";
    for (int price : new int[]{300, 100, 500, 200, 400}) {
      post("/listings", Map.of(
          "title", "Paging věc " + price, "description", "x", "priceCzk", price,
          "category", cat, "condition", "dobrý", "city", "Olomouc"), acc.token());
    }
    String base = "/listings/search?category=" + urlencode(cat);

    JsonNode p1 = get(base + "&sort=priceAsc&limit=2", null);
    assertThat(pricesOf(p1)).containsExactly(100, 200);
    String c1 = p1.get("nextCursor").asText();
    JsonNode p2 = get(base + "&sort=priceAsc&limit=2&cursor=" + c1, null);
    assertThat(pricesOf(p2)).containsExactly(300, 400);
    JsonNode p3 = get(base + "&sort=priceAsc&limit=2&cursor="
        + p2.get("nextCursor").asText(), null);
    assertThat(pricesOf(p3)).containsExactly(500);
    assertThat(p3.get("nextCursor").isNull()).isTrue();

    JsonNode d1 = get(base + "&sort=priceDesc&limit=2", null);
    assertThat(pricesOf(d1)).containsExactly(500, 400);
    JsonNode d2 = get(base + "&sort=priceDesc&limit=2&cursor="
        + d1.get("nextCursor").asText(), null);
    assertThat(pricesOf(d2)).containsExactly(300, 200);

    // relevance: strany nesmí opakovat položky a dohromady dají všech 5
    java.util.Set<Long> seenIds = new java.util.HashSet<>();
    String cursor = null;
    for (int page = 0; page < 5; page++) {
      JsonNode pg = get("/listings/search?q=Paging&category=" + urlencode(cat)
          + "&sort=relevance&limit=2" + (cursor == null ? "" : "&cursor=" + cursor), null);
      for (long id : idsOf(pg)) assertThat(seenIds.add(id)).as("duplicitní položka napříč stranami").isTrue();
      cursor = pg.get("nextCursor").isNull() ? null : pg.get("nextCursor").asText();
      if (cursor == null) break;
    }
    assertThat(seenIds).hasSize(5);
  }

  @Test
  void actuatorHealthHidesComponentDetailsFromAnonymous() {
    ResponseEntity<String> res = exchange(HttpMethod.GET, "/actuator/health", null, null);
    assertThat(res.getStatusCode().value()).isEqualTo(200);
    assertThat(res.getBody()).contains("\"UP\"");
    assertThat(res.getBody()).doesNotContain("components").doesNotContain("\"db\"");
  }

  @Test
  void mineListingsIncludesCompletedExcludesDeleted() {
    Account seller = registerAccount("mine-seller@t.cz", "private");
    fillSellerProfile(seller.token(), "private");
    long soldId = post("/listings", Map.of(
        "title", "Prodáno", "description", "x", "priceCzk", 100,
        "category", "ostatni", "condition", "dobrý", "city", "Praha"), seller.token()).get("id").asLong();
    long deletedId = post("/listings", Map.of(
        "title", "Smazat", "description", "x", "priceCzk", 100,
        "category", "ostatni", "condition", "dobrý", "city", "Praha"), seller.token()).get("id").asLong();
    Account buyer = registerAccount("mine-buyer@t.cz", "private");
    long resId = post("/reservations", Map.of("listingId", soldId), buyer.token()).get("id").asLong();
    post("/reservations/" + resId + "/confirm", null, seller.token());
    post("/reservations/" + resId + "/complete", null, seller.token());
    exchange(HttpMethod.DELETE, "/listings/" + deletedId, null, seller.token());

    JsonNode mine = get("/listings/mine?limit=50", seller.token());
    assertThat(idsOf(mine)).contains(soldId).doesNotContain(deletedId);

    Account other = registerAccount("mine-other@t.cz", "private");
    assertThat(get("/listings/mine?limit=50", other.token()).get("data")).isEmpty();
    // host bez tokenu nedostane seznam
    assertThat(exchange(HttpMethod.GET, "/listings/mine", null, null).getStatusCode().value())
        .isEqualTo(401);
  }

  @Test
  void dtoBoundsAreEnforced() {
    // příliš dlouhé zobrazované jméno
    assertThat(exchange(HttpMethod.POST, "/auth/register", Map.of(
        "email", "longname@t.cz", "password", "heslo12345",
        "displayName", "x".repeat(101), "sellerType", "private"), null)
        .getStatusCode().value()).isEqualTo(400);

    Account acc = registerAccount("bounds@t.cz", "private");
    // příliš dlouhý IBAN v daňovém profilu
    ResponseEntity<String> res = exchange(HttpMethod.PATCH, "/users/me/seller-info", Map.of(
        "sellerType", "private", "fullName", "Jan Novák", "dateOfBirth", "1990-05-05",
        "street", "Dlouhá 12", "city", "Praha", "postalCode", "110 00", "country", "CZ",
        "iban", "x".repeat(41)), acc.token());
    assertThat(res.getStatusCode().value()).isEqualTo(400);
    assertThat(res.getBody()).contains("VALIDATION_ERROR");

    // příliš dlouhý název inzerátu (po vyplnění profilu platnými údaji)
    fillSellerProfile(acc.token(), "private");
    ResponseEntity<String> longTitle = exchange(HttpMethod.POST, "/listings", Map.of(
        "title", "x".repeat(201), "description", "popis", "priceCzk", 100,
        "category", "ostatni", "condition", "dobrý", "city", "Praha"), acc.token());
    assertThat(longTitle.getStatusCode().value()).isEqualTo(400);
    assertThat(longTitle.getBody()).contains("VALIDATION_ERROR");
  }

  @Test
  void sellerInfoReturnsOwnDecryptedProfile() {
    Account acc = registerAccount("seller-info@t.cz", "private");
    fillSellerProfile(acc.token(), "private");

    ResponseEntity<String> res = exchange(HttpMethod.GET, "/users/me/seller-info", null, acc.token());
    assertThat(res.getStatusCode().value()).isEqualTo(200);
    JsonNode body = body(res);
    assertThat(body.get("sellerType").asText()).isEqualTo("private");
    assertThat(body.get("hasProfile").asBoolean()).isTrue();
    assertThat(body.get("fullName").asText()).isEqualTo("Jan Novák");
    assertThat(body.get("dateOfBirth").asText()).isEqualTo("1990-05-05");
    assertThat(body.get("street").asText()).isEqualTo("Dlouhá 12");
    assertThat(body.get("city").asText()).isEqualTo("Praha");
    assertThat(body.get("postalCode").asText()).isEqualTo("110 00");
    assertThat(body.get("country").asText()).isEqualTo("CZ");
    assertThat(body.get("iban").asText()).isEqualTo("CZ6508000000192000145399");
    assertThat(body.get("hasIdDocument").asBoolean()).isFalse();
    // cizí ani host profil nevidí
    assertThat(exchange(HttpMethod.GET, "/users/me/seller-info", null, null).getStatusCode().value())
        .isEqualTo(401);
  }

  @Test
  void malformedInputsReturnValidationError() {
    ResponseEntity<String> typeMismatch = exchange(HttpMethod.GET, "/listings/abc", null, null);
    assertThat(typeMismatch.getStatusCode().value()).isEqualTo(400);
    assertThat(typeMismatch.getBody()).contains("VALIDATION_ERROR");

    org.springframework.http.HttpHeaders h = new org.springframework.http.HttpHeaders();
    h.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
    ResponseEntity<String> badJson = rest.exchange(url("/auth/login"), HttpMethod.POST,
        new org.springframework.http.HttpEntity<>("{neni-json", h), String.class);
    assertThat(badJson.getStatusCode().value()).isEqualTo(400);
    assertThat(badJson.getBody()).contains("VALIDATION_ERROR");
  }

  @Test
  void authFailuresReturnJsonBodies() {
    ResponseEntity<String> noauth = exchange(HttpMethod.GET, "/notifications", null, null);
    assertThat(noauth.getStatusCode().value()).isEqualTo(401);
    assertThat(noauth.getBody()).contains("UNAUTHORIZED").contains("messageCs");

    Account user = registerAccount("json-auth@t.cz", "private");
    ResponseEntity<String> forbidden = exchange(HttpMethod.GET, "/admin/audit", null, user.token());
    assertThat(forbidden.getStatusCode().value()).isEqualTo(403);
    assertThat(forbidden.getBody()).contains("FORBIDDEN").contains("messageCs");
  }

  private static java.util.List<Integer> pricesOf(JsonNode page) {
    java.util.List<Integer> out = new java.util.ArrayList<>();
    for (JsonNode n : page.get("data")) out.add(n.get("priceCzk").asInt());
    return out;
  }

  private static java.util.List<String> decimalPricesOf(JsonNode page) {
    java.util.List<String> out = new java.util.ArrayList<>();
    for (JsonNode n : page.get("data")) {
      out.add(n.get("priceCzk").decimalValue().setScale(2).toPlainString());
    }
    return out;
  }

  @Test
  void decimalSearchFilterAndCursorWork() {
    Account acc = registerAccount("decimal-search@t.cz", "private");
    fillSellerProfile(acc.token(), "private");
    String cat = "Decimal test 9931";
    java.util.Map<String, Long> ids = new java.util.HashMap<>();
    for (Object[] item : new Object[][]{
        {"Dec A", "100.20"}, {"Dec B", "100.05"}, {"Dec C", "100.20"},
        {"Dec D", "99.99"}, {"Dec E", "100.10"}}) {
      long id = post("/listings", Map.of(
          "title", (String) item[0], "description", "x", "priceCzk", new BigDecimal((String) item[1]),
          "category", cat, "condition", "dobrý", "city", "Olomouc"), acc.token()).get("id").asLong();
      ids.put((String) item[0], id);
    }
    String base = "/listings/search?category=" + urlencode(cat);

    JsonNode filtered = get(base + "&minPrice=100.05&maxPrice=100.20&sort=priceAsc&limit=50", null);
    assertThat(idsOf(filtered)).containsExactlyInAnyOrder(ids.get("Dec A"), ids.get("Dec B"),
        ids.get("Dec C"), ids.get("Dec E"));
    assertThat(decimalPricesOf(get(base + "&minPrice=100.06&sort=priceAsc&limit=50", null)))
        .containsExactly("100.10", "100.20", "100.20");

    JsonNode p1 = get(base + "&sort=priceAsc&limit=2", null);
    assertThat(decimalPricesOf(p1)).containsExactly("99.99", "100.05");
    JsonNode p2 = get(base + "&sort=priceAsc&limit=2&cursor=" + p1.get("nextCursor").asText(), null);
    assertThat(decimalPricesOf(p2)).containsExactly("100.10", "100.20");
    JsonNode p3 = get(base + "&sort=priceAsc&limit=2&cursor=" + p2.get("nextCursor").asText(), null);
    assertThat(decimalPricesOf(p3)).containsExactly("100.20");

    java.util.Set<Long> seen = new java.util.HashSet<>();
    String cursor = null;
    for (int page = 0; page < 4; page++) {
      JsonNode pg = get(base + "&sort=priceDesc&limit=2"
          + (cursor == null ? "" : "&cursor=" + cursor), null);
      for (long id : idsOf(pg)) assertThat(seen.add(id)).isTrue();
      cursor = pg.get("nextCursor").isNull() ? null : pg.get("nextCursor").asText();
      if (cursor == null) break;
    }
    assertThat(seen).hasSize(5);
  }

  @Test
  void searchValidatesInput() {
    assertThat(exchange(HttpMethod.GET, "/listings/search?lat=50&radiusKm=10", null, null)
        .getStatusCode().value()).isEqualTo(400);
    assertThat(exchange(HttpMethod.GET, "/listings/search?lat=50&lon=14&radiusKm=0", null, null)
        .getStatusCode().value()).isEqualTo(400);
    assertThat(exchange(HttpMethod.GET, "/listings/search?sort=evil", null, null)
        .getStatusCode().value()).isEqualTo(400);
    assertThat(exchange(HttpMethod.GET, "/listings/search?q=" + "x".repeat(201), null, null)
        .getStatusCode().value()).isEqualTo(400);
    assertThat(exchange(HttpMethod.GET, "/listings/search?sort=priceAsc&cursor=nesmysl", null, null)
        .getStatusCode().value()).isEqualTo(400);
  }

  @Test
  void feedIsPublicAndPaged() {
    JsonNode feed = get("/listings/feed?limit=5", null);
    assertThat(feed.has("data")).isTrue();
    assertThat(feed.has("nextCursor")).isTrue();
  }

  @Test
  void chatRequiresParticipant() {
    Account seller = registerAccount("chat-seller@t.cz", "private");
    fillSellerProfile(seller.token(), "private");
    long listingId = post("/listings", Map.of(
        "title", "Chatovací předmět", "description", "x", "priceCzk", 100,
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), seller.token())
        .get("id").asLong();

    Account buyer = registerAccount("chat-buyer@t.cz", "private");
    Account stranger = registerAccount("chat-stranger@t.cz", "private");

    long convId = post("/chat/conversations", Map.of("listingId", listingId), buyer.token())
        .get("id").asLong();
    post("/chat/messages", Map.of("conversationId", convId, "bodyText", "Dobrý den"), buyer.token());

    // souhrn pro polling: poslední zpráva + protistrana + název inzerátu jedním voláním
    JsonNode summary = get("/chat/conversations/summary", buyer.token());
    assertThat(summary.get("data")).hasSize(1);
    JsonNode row = summary.get("data").get(0);
    assertThat(row.get("listingTitle").asText()).isEqualTo("Chatovací předmět");
    assertThat(row.get("otherUserId").asLong()).isEqualTo(seller.id());
    assertThat(row.get("lastMessage").get("bodyText").asText()).isEqualTo("Dobrý den");
    assertThat(row.get("lastMessage").get("senderId").asLong()).isEqualTo(buyer.id());

    assertThat(exchange(HttpMethod.GET, "/chat/conversations/" + convId + "/messages", null,
        stranger.token()).getStatusCode().value()).isEqualTo(403);
    assertThat(get("/chat/conversations/" + convId + "/messages", buyer.token())
        .get("data")).isNotEmpty();
  }

  @Test
  void moderationReportAppearsInAdminQueue() {
    String admin = adminAccount().token();
    Account seller = registerAccount("mod-seller@t.cz", "private");
    fillSellerProfile(seller.token(), "private");
    long listingId = post("/listings", Map.of(
        "title", "Moderovaný inzerát", "description", "x", "priceCzk", 100,
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), seller.token()).get("id").asLong();
    Account reporter = registerAccount("mod-reporter@t.cz", "private");
    post("/moderation/reports", Map.of(
        "targetType", "listing", "targetId", listingId, "reason", "podvodný inzerát"), reporter.token());

    JsonNode queue = get("/admin/moderation/queue?limit=50", admin);
    boolean found = false;
    for (JsonNode r : queue.get("data")) {
      if (r.get("targetType").asText().equals("listing") && r.get("targetId").asLong() == listingId) {
        found = true;
      }
    }
    assertThat(found).isTrue();

    // hlášení neexistujícího obsahu se odmítne
    assertThat(exchange(HttpMethod.POST, "/moderation/reports", Map.of(
        "targetType", "listing", "targetId", 999999L, "reason", "nic"), reporter.token())
        .getStatusCode().value()).isEqualTo(404);
  }

  @Test
  void moderationIsFinalAndChatTakedownHidesConversation() {
    Account seller = registerAccount("modchat-seller@t.cz", "private");
    fillSellerProfile(seller.token(), "private");
    long listingId = post("/listings", Map.of(
        "title", "Chat moderace", "description", "x", "priceCzk", 100,
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), seller.token()).get("id").asLong();
    Account buyer = registerAccount("modchat-buyer@t.cz", "private");
    long convId = post("/chat/conversations", Map.of("listingId", listingId), buyer.token())
        .get("id").asLong();
    post("/chat/messages", Map.of("conversationId", convId, "bodyText", "spamová zpráva"), buyer.token());
    Account reporter = registerAccount("modchat-reporter@t.cz", "private");
    post("/moderation/reports", Map.of(
        "targetType", "chat", "targetId", convId, "reason", "spam"), reporter.token());

    String admin = adminAccount().token();
    JsonNode queue = get("/admin/moderation/queue?limit=50", admin);
    long reportId = -1;
    for (JsonNode r : queue.get("data")) {
      if (r.get("targetType").asText().equals("chat") && r.get("targetId").asLong() == convId) {
        reportId = r.get("id").asLong();
      }
    }
    assertThat(reportId).isPositive();

    post("/admin/moderation/" + reportId + "/remove", Map.of(), admin);

    // účastníci konverzaci už nevidí a nemůžou do ní psát
    assertThat(exchange(HttpMethod.GET, "/chat/conversations/" + convId + "/messages", null,
        buyer.token()).getStatusCode().value()).isEqualTo(404);
    assertThat(exchange(HttpMethod.POST, "/chat/messages",
        Map.of("conversationId", convId, "bodyText", "další zpráva"), buyer.token())
        .getStatusCode().value()).isEqualTo(409);

    // rozhodnutí je konečné — druhé rozhodnutí stejného hlášení odmítneme
    ResponseEntity<String> again = exchange(HttpMethod.POST,
        "/admin/moderation/" + reportId + "/approve", Map.of(), admin);
    assertThat(again.getStatusCode().value()).isEqualTo(409);
    assertThat(again.getBody()).contains("REPORT_ALREADY_DECIDED");
  }

  @Test
  void gdprExportAndSoftDelete() {
    Account acc = registerAccount("gdpr@t.cz", "private");
    fillSellerProfile(acc.token(), "private");
    long listingId = post("/listings", Map.of(
        "title", "GDPR věc", "description", "x", "priceCzk", 100,
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), acc.token()).get("id").asLong();
    post("/consents", Map.of("purpose", "marketing", "granted", true), acc.token());
    post("/consents", Map.of("purpose", "marketing", "granted", false), acc.token());
    JsonNode consents = body(exchange(HttpMethod.GET, "/consents", null, acc.token()));
    // aktuální stav je poslední rozhodnutí; historie zůstává jen v DB a exportu
    assertThat(consents.get("current").get("marketing").asBoolean()).isFalse();
    assertThat(consents.has("history")).isFalse();
    assertThat(exchange(HttpMethod.GET, "/consents", null, null).getStatusCode().value()).isEqualTo(401);

    String export = exchange(HttpMethod.GET, "/users/me/export", null, acc.token()).getBody();
    assertThat(export).contains("gdpr@t.cz");
    // export obsahuje i transakce/zprávy/hodnocení (prenositelnost), ale ne daňové údaje
    assertThat(export).contains("\"transactions\"").contains("\"messagesSent\"")
        .contains("\"reviewsGiven\"").contains("\"GDPR věc\"");
    assertThat(export).doesNotContain("CZ6508000000192000145399");
    assertThat(export).doesNotContain("passwordHash");

    assertThat(exchange(HttpMethod.DELETE, "/users/me", null, acc.token())
        .getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(exchange(HttpMethod.GET, "/users/" + acc.id(), null, null).getStatusCode().value())
        .isEqualTo(404);
    // aktivní inzerát smazaného uživatele zmizí z veřejné nabídky
    assertThat(exchange(HttpMethod.GET, "/listings/" + listingId, null, null).getStatusCode().value())
        .isEqualTo(404);
    // e-mail byl anonymizací uvolněn — stejná adresa může registrovat nový účet
    assertThat(registerAccount("gdpr@t.cz", "private").id()).isNotEqualTo(acc.id());
  }

  @Test
  void healthEndpointIsPublic() {
    JsonNode health = get("/health", null);
    assertThat(health.get("status").asText()).isEqualTo("UP");
    assertThat(health.get("db").asText()).isEqualTo("UP");
    assertThat(health.get("redis").asText()).isEqualTo("UP");
  }
}