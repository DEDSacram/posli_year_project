package cz.bazar.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

/**
 * Životní cyklus obchodu: rezervace → dokončení → hodnocení, právo spotřebitele
 * na odstoupení od smlouvy a přehled obchodů prodejce.
 */
class TransactionLifecycleIT extends AbstractIntegrationTest {

  private record Party(Account account, long listingId) {}

  private Party party(String email, String sellerType) {
    Account acc = registerAccount(email, sellerType);
    fillSellerProfile(acc.token(), sellerType);
    long listingId = post("/listings", Map.of(
        "title", "Věc " + email, "description", "Popis", "priceCzk", 2000,
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), acc.token())
        .get("id").asLong();
    return new Party(acc, listingId);
  }

  /** Samostatný inzerát téhož prodávajícího (stejná cena 2000 jako u party()). */
  private long newListing(String title, Party seller) {
    return post("/listings", Map.of(
        "title", title, "description", "Popis", "priceCzk", 2000,
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), seller.account().token())
        .get("id").asLong();
  }

  /** Kompletní obchod: pending rezervace → potvrzení prodejcem → dokončení (vznik transakce). */
  private long completedSale(String sellerToken, long listingId, String buyerToken) {
    long resId = post("/reservations", Map.of("listingId", listingId), buyerToken).get("id").asLong();
    post("/reservations/" + resId + "/confirm", null, sellerToken);
    return post("/reservations/" + resId + "/complete", null, sellerToken).get("id").asLong();
  }

  @Test
  void reserveCompleteAndReviewFlow() {
    Party seller = party("flow-seller@t.cz", "private");
    Account buyer = registerAccount("flow-buyer@t.cz", "private");

    JsonNode reservation = post("/reservations", Map.of("listingId", seller.listingId()), buyer.token());
    assertThat(reservation.get("status").asText()).isEqualTo("pending");
    assertThat(reservation.get("priceCzk").asInt()).isEqualTo(2000); // snapshot ceny
    assertThat(reservation.get("role").asText()).isEqualTo("buyer");
    long resId = reservation.get("id").asLong();

    JsonNode confirmed = post("/reservations/" + resId + "/confirm", null, seller.account().token());
    assertThat(confirmed.get("status").asText()).isEqualTo("confirmed");
    JsonNode tx = post("/reservations/" + resId + "/complete", null, seller.account().token());
    assertThat(tx.get("status").asText()).isEqualTo("completed");
    long txId = tx.get("id").asLong();

    JsonNode review = post("/transactions/" + txId + "/review",
        Map.of("rating", 5, "text", "Skvělý prodej"), buyer.token());
    assertThat(review.get("verifiedPurchase").asBoolean()).isTrue();
    assertThat(review.get("rating").asInt()).isEqualTo(5);

    // druhé hodnocení stejné transakce není možné
    assertThat(exchange(HttpMethod.POST, "/transactions/" + txId + "/review",
        Map.of("rating", 1, "text", "znovu"), buyer.token()).getStatusCode().value())
        .isEqualTo(409);
  }

  @Test
  void decimalPricesAreSnapshottedAndSummedInOverview() {
    Account seller = registerAccount("dec-tx-seller@t.cz", "private");
    fillSellerProfile(seller.token(), "private");
    Account buyer = registerAccount("dec-tx-buyer@t.cz", "private");

    long listingA = post("/listings", Map.of(
        "title", "Desetinná věc A", "description", "Popis", "priceCzk", new BigDecimal("1999.90"),
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), seller.token())
        .get("id").asLong();
    long listingB = post("/listings", Map.of(
        "title", "Desetinná věc B", "description", "Popis", "priceCzk", new BigDecimal("150.10"),
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), seller.token())
        .get("id").asLong();

    JsonNode resA = post("/reservations", Map.of("listingId", listingA), buyer.token());
    assertThat(resA.get("priceCzk").decimalValue()).isEqualByComparingTo("1999.90");
    post("/reservations/" + resA.get("id").asLong() + "/confirm", null, seller.token());
    post("/reservations/" + resA.get("id").asLong() + "/complete", null, seller.token());

    JsonNode resB = post("/reservations", Map.of("listingId", listingB), buyer.token());
    assertThat(resB.get("priceCzk").decimalValue()).isEqualByComparingTo("150.10");
    post("/reservations/" + resB.get("id").asLong() + "/confirm", null, seller.token());
    post("/reservations/" + resB.get("id").asLong() + "/complete", null, seller.token());

    JsonNode asSeller = get("/transactions/overview", seller.token()).get("asSeller");
    assertThat(asSeller.get("revenueCzk").decimalValue()).isEqualByComparingTo("2150.00");
  }

  @Test
  void reservationIsIdempotent() {
    Party seller = party("idem-seller@t.cz", "private");
    Account buyer = registerAccount("idem-buyer@t.cz", "private");

    long first = post("/reservations", Map.of("listingId", seller.listingId()), buyer.token())
        .get("id").asLong();
    long second = post("/reservations", Map.of("listingId", seller.listingId()), buyer.token())
        .get("id").asLong();

    assertThat(second).isEqualTo(first);
  }

  @Test
  void bothParticipantsCanReviewCompletedPurchaseButOutsiderCannot() {
    Party seller = party("only-seller@t.cz", "private");
    Account buyer = registerAccount("only-buyer@t.cz", "private");
    Account outsider = registerAccount("only-outsider@t.cz", "private");
    long txId = completedSale(seller.account().token(), seller.listingId(), buyer.token());

    // kupující hodnotí prodejce
    JsonNode buyerReview = post("/transactions/" + txId + "/review",
        Map.of("rating", 5, "text", "Skvělý prodejce"), buyer.token());
    assertThat(buyerReview.get("revieweeRole").asText()).isEqualTo("seller");
    // prodejce hodnotí kupujícího
    JsonNode sellerReview = post("/transactions/" + txId + "/review",
        Map.of("rating", 4, "text", "Bezproblémový kupující"), seller.account().token());
    assertThat(sellerReview.get("revieweeRole").asText()).isEqualTo("buyer");
    assertThat(sellerReview.get("revieweeId").asLong()).isEqualTo(buyer.id());
    // každý jen jednou
    assertThat(exchange(HttpMethod.POST, "/transactions/" + txId + "/review",
        Map.of("rating", 1, "text", "znovu"), seller.account().token())
        .getStatusCode().value()).isEqualTo(409);
    // cizí uživatel hodnotit nesmí
    assertThat(exchange(HttpMethod.POST, "/transactions/" + txId + "/review",
        Map.of("rating", 1, "text", "cizí"), outsider.token())
        .getStatusCode().value()).isEqualTo(403);
  }

  @Test
  void buyerCanWithdrawFromTraderWithin14Days() {
    Party seller = party("wd-seller@t.cz", "trader");
    Account buyer = registerAccount("wd-buyer@t.cz", "private");
    long txId = completedSale(seller.account().token(), seller.listingId(), buyer.token());

    JsonNode rights = get("/transactions/" + txId + "/withdrawal-rights", buyer.token());
    assertThat(rights.get("applies").asBoolean()).isTrue();
    assertThat(rights.get("eligible").asBoolean()).isTrue();
    assertThat(rights.get("days").asInt()).isEqualTo(14);

    JsonNode out = post("/transactions/" + txId + "/withdraw",
        Map.of("reason", "zboží neodpovídalo popisu"), buyer.token());
    assertThat(out.get("status").asText()).isEqualTo("withdrawn");

    // inzerát se po odstoupení vrací do nabídky (veřejně viditelný a aktivní)
    JsonNode relisted = get("/listings/" + seller.listingId(), null);
    assertThat(relisted.get("status").asText()).isEqualTo("active");

    // odstoupený obchod už není dokončený pro účely hodnocení
    assertThat(exchange(HttpMethod.POST, "/transactions/" + txId + "/review",
        Map.of("rating", 5, "text", "hodnocení"), buyer.token()).getStatusCode().value())
        .isEqualTo(400);
  }

  @Test
  void multiplePendingReservationsAreAllowedButConfirmedBlocksOthersAndDeletion() {
    Party seller = party("second-seller@t.cz", "private");
    Account buyer1 = registerAccount("second-buyer1@t.cz", "private");
    Account buyer2 = registerAccount("second-buyer2@t.cz", "private");

    JsonNode res1 = post("/reservations", Map.of("listingId", seller.listingId()), buyer1.token());
    assertThat(res1.get("status").asText()).isEqualTo("pending");
    // víc čekajících rezervací na inzerát je povoleno
    JsonNode res2 = post("/reservations", Map.of("listingId", seller.listingId()), buyer2.token());
    assertThat(res2.get("status").asText()).isEqualTo("pending");

    // potvrzení jedné rezervace zruší ostatní pending a zablokuje nové
    post("/reservations/" + res1.get("id").asLong() + "/confirm", null, seller.account().token());
    assertThat(get("/reservations/mine?role=buyer", buyer2.token()).get("data")).isEmpty();

    ResponseEntity<String> res = exchange(HttpMethod.POST, "/reservations",
        Map.of("listingId", seller.listingId()), buyer2.token());
    assertThat(res.getStatusCode().value()).isEqualTo(409);
    assertThat(res.getBody()).contains("LISTING_RESERVED");

    // a inzerát s potvrzenou rezervací nejde smazat
    ResponseEntity<String> del = exchange(HttpMethod.DELETE, "/listings/" + seller.listingId(),
        null, seller.account().token());
    assertThat(del.getStatusCode().value()).isEqualTo(409);
    // pending rezervace smazání neblokuje, jen se zruší
    Account buyer3 = registerAccount("second-buyer3@t.cz", "private");
    Party seller2 = party("second-seller2@t.cz", "private");
    post("/reservations", Map.of("listingId", seller2.listingId()), buyer3.token());
    assertThat(exchange(HttpMethod.DELETE, "/listings/" + seller2.listingId(), null,
        seller2.account().token()).getStatusCode().value()).isEqualTo(200);
    assertThat(get("/reservations/mine?role=buyer", buyer3.token()).get("data")).isEmpty();
  }

  @Test
  void privateSellerPurchaseHasNoWithdrawalRight() {
    Party seller = party("wd-private@t.cz", "private");
    Account buyer = registerAccount("wd-buyer2@t.cz", "private");
    long txId = completedSale(seller.account().token(), seller.listingId(), buyer.token());

    ResponseEntity<String> res = exchange(HttpMethod.POST, "/transactions/" + txId + "/withdraw",
        Map.of("reason", "chci zpět"), buyer.token());

    assertThat(res.getStatusCode().value()).isEqualTo(400);
    assertThat(body(res).get("code").asText()).isEqualTo("WITHDRAWAL_NOT_APPLIES");
  }

  @Test
  void sellerCannotWithdrawInsteadOfBuyer() {
    Party seller = party("wd-seller2@t.cz", "trader");
    Account buyer = registerAccount("wd-buyer3@t.cz", "private");
    long txId = completedSale(seller.account().token(), seller.listingId(), buyer.token());

    ResponseEntity<String> res = exchange(HttpMethod.POST, "/transactions/" + txId + "/withdraw",
        Map.of("reason", "nechci to"), seller.account().token());

    assertThat(res.getStatusCode().value()).isEqualTo(403);
    assertThat(body(res).get("code").asText()).isEqualTo("ONLY_BUYER");
  }

  @Test
  void outsiderCannotSeeTransaction() {
    Party seller = party("out-seller@t.cz", "private");
    Account buyer = registerAccount("out-buyer@t.cz", "private");
    Account stranger = registerAccount("out-stranger@t.cz", "private");
    long txId = completedSale(seller.account().token(), seller.listingId(), buyer.token());

    assertThat(exchange(HttpMethod.GET, "/transactions/" + txId + "/withdrawal-rights", null,
        stranger.token()).getStatusCode().value()).isEqualTo(403);
  }

  @Test
  void dealOverviewAggregatesSellerAndIncludesEarnedRating() {
    Party seller = party("ov-seller@t.cz", "private");
    // inzerát po dokončení obchodu přechází do stavu completed a už se nedá
    // rezervovat, takže každý obchod potřebuje vlastní inzerát
    long listingA = seller.listingId();
    long listingB = newListing("Druhý inzerát přehledu", seller);
    long listingC = newListing("Třetí inzerát přehledu", seller);

    // dva dokončené obchody a jedna čekající rezervace (ta není obchod)
    for (int i = 0; i < 2; i++) {
      Account buyer = registerAccount("ov-buyer" + i + "@t.cz", "private");
      long txId = completedSale(seller.account().token(),
          i == 0 ? listingA : listingB, buyer.token());
      post("/transactions/" + txId + "/review",
          Map.of("rating", i == 0 ? 5 : 4, "text", "dobrý obchod"), buyer.token());
    }
    Account reserver = registerAccount("ov-buyer-x@t.cz", "private");
    post("/reservations", Map.of("listingId", listingC), reserver.token());

    JsonNode overview = get("/transactions/overview", seller.account().token());
    JsonNode asSeller = overview.get("asSeller");
    assertThat(asSeller.get("completed").asLong()).isEqualTo(2);
    assertThat(asSeller.get("reserved").asLong()).isEqualTo(1);
    assertThat(asSeller.has("cancelled")).isFalse();
    assertThat(asSeller.get("revenueCzk").asLong()).isEqualTo(4000);
    assertThat(asSeller.get("ratingCount").asLong()).isEqualTo(2);
    assertThat(asSeller.get("ratingAverage").asDouble()).isEqualTo(4.5);

    // pohled kupce neobsahuje prodejní agregáty
    assertThat(overview.get("asBuyer").has("revenueCzk")).isFalse();
  }

  @Test
  void reservationsAndTransactionsAreSeparatedAndFilteredByRole() {
    Party seller = party("role-seller@t.cz", "private");
    Account buyer = registerAccount("role-buyer@t.cz", "private");
    long resId = post("/reservations", Map.of("listingId", seller.listingId()), buyer.token())
        .get("id").asLong();

    // rezervace je vidět v aktivních rezervacích, ale ještě není obchod
    assertThat(get("/reservations/mine?role=buyer", buyer.token()).get("data")).hasSize(1);
    assertThat(get("/reservations/mine?role=seller", buyer.token()).get("data")).isEmpty();
    assertThat(get("/reservations/mine?role=seller", seller.account().token()).get("data")).hasSize(1);
    assertThat(get("/transactions/mine", buyer.token()).get("data")).isEmpty();
    assertThat(get("/transactions/mine", seller.account().token()).get("data")).isEmpty();

    post("/reservations/" + resId + "/confirm", null, seller.account().token());
    post("/reservations/" + resId + "/complete", null, seller.account().token());

    assertThat(get("/reservations/mine", buyer.token()).get("data")).isEmpty();
    assertThat(get("/transactions/mine?role=buyer", buyer.token()).get("data")).hasSize(1);
    assertThat(get("/transactions/mine?role=seller", buyer.token()).get("data")).isEmpty();
    assertThat(get("/transactions/mine?role=seller", seller.account().token()).get("data")).hasSize(1);
    assertThat(get("/transactions/mine", seller.account().token()).get("data")).hasSize(1);
  }

  @Test
  void completedListingIsHiddenFromPublicButVisibleToParticipants() {
    Account sellerAcc = registerAccount("vis-seller@t.cz", "private");
    fillSellerProfile(sellerAcc.token(), "private");
    Account buyer = registerAccount("vis-buyer@t.cz", "private");
    Account stranger = registerAccount("vis-stranger@t.cz", "private");

    // unikátní titulek/slůvko izoluje test od ostatních IT tříd sdílejících databázi
    long listingId = post("/listings", Map.of(
        "title", "Viditelny obchod 7788", "description", "Popis", "priceCzk", 2000,
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), sellerAcc.token())
        .get("id").asLong();
    assertThat(idsOf(get("/listings/search?q=Viditelny", null))).contains(listingId);

    long resId = post("/reservations", Map.of("listingId", listingId), buyer.token())
        .get("id").asLong();
    post("/reservations/" + resId + "/confirm", null, sellerAcc.token());
    assertThat(post("/reservations/" + resId + "/complete", null, sellerAcc.token())
        .get("status").asText()).isEqualTo("completed");

    // cizí inzerát po dokončení nevidí — 404 s LISTING_NOT_FOUND
    ResponseEntity<String> outsider = exchange(HttpMethod.GET, "/listings/" + listingId, null,
        stranger.token());
    assertThat(outsider.getStatusCode().value()).isEqualTo(404);
    assertThat(body(outsider).get("code").asText()).isEqualTo("LISTING_NOT_FOUND");

    // prodejce a kupující inzerát dál vidí (ve stavu completed)
    assertThat(get("/listings/" + listingId, sellerAcc.token()).get("status").asText())
        .isEqualTo("completed");
    assertThat(get("/listings/" + listingId, buyer.token()).get("status").asText())
        .isEqualTo("completed");

    // ve vyhledávání už není — search filtruje pouze inzeráty se stavem active
    assertThat(idsOf(get("/listings/search?q=Viditelny", null))).doesNotContain(listingId);
  }

  private static java.util.List<Long> idsOf(JsonNode page) {
    java.util.List<Long> ids = new java.util.ArrayList<>();
    for (JsonNode n : page.get("data")) ids.add(n.get("id").asLong());
    return ids;
  }

  @Test
  void invalidRoleIsRejected() {
    String any = registerUser("role-invalid@t.cz", "private");
    ResponseEntity<String> res = exchange(HttpMethod.GET, "/transactions/mine?role=root", null, any);
    assertThat(res.getStatusCode().value()).isEqualTo(400);
    assertThat(body(res).get("code").asText()).isEqualTo("INVALID_ROLE");
    ResponseEntity<String> resRes = exchange(HttpMethod.GET, "/reservations/mine?role=root", null, any);
    assertThat(resRes.getStatusCode().value()).isEqualTo(400);
    assertThat(body(resRes).get("code").asText()).isEqualTo("INVALID_ROLE");
  }

  @Test
  void listingRightsInfoReflectsSellerTypeSnapshot() {
    Party trader = party("rights-trader@t.cz", "trader");
    JsonNode info = get("/listings/" + trader.listingId() + "/rights-info", null);
    assertThat(info.get("withdrawalApplies").asBoolean()).isTrue();
    assertThat(info.get("explanationCs").asText()).contains("1829");

    Party priv = party("rights-private@t.cz", "private");
    assertThat(get("/listings/" + priv.listingId() + "/rights-info", null)
        .get("withdrawalApplies").asBoolean()).isFalse();
  }
}