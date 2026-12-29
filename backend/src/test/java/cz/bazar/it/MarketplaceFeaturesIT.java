package cz.bazar.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.*;

/** Chat report detail, cenové nabídky, přiřazení rezervace a hodnocení kupujících. */
class MarketplaceFeaturesIT extends AbstractIntegrationTest {

  private record Seller(Account account, long listingId) {}

  private Seller sellerWithListing(String email, int price) {
    Account acc = registerAccount(email, "private");
    fillSellerProfile(acc.token(), "private");
    long listingId = post("/listings", Map.of(
        "title", "Věc " + email, "description", "Popis", "priceCzk", price,
        "category", "Jiné", "condition", "dobrý", "city", "Praha"), acc.token())
        .get("id").asLong();
    return new Seller(acc, listingId);
  }

  @Test
  void sellerAcceptsOfferChangesPriceAndAssignsReservation() {
    Seller seller = sellerWithListing("offer-seller@t.cz", 2000);
    Account buyer = registerAccount("offer-buyer@t.cz", "private");

    long convId = post("/chat/conversations", Map.of("listingId", seller.listingId()), buyer.token())
        .get("id").asLong();
    JsonNode offer = post("/chat/messages", Map.of(
        "conversationId", convId, "bodyText", "Nabízím 1500 Kč", "offerPriceCzk", 1500), buyer.token());
    assertThat(offer.get("kind").asText()).isEqualTo("offer");
    assertThat(offer.get("offerStatus").asText()).isEqualTo("pending");
    assertThat(offer.get("offerPriceCzk").decimalValue()).isEqualByComparingTo("1500");
    long offerId = offer.get("id").asLong();

    // kupující nabídku přijmout nesmí
    assertThat(exchange(HttpMethod.POST,
        "/chat/conversations/" + convId + "/offers/" + offerId + "/accept", Map.of(), buyer.token())
        .getStatusCode().value()).isEqualTo(403);

    JsonNode detail = post("/chat/conversations/" + convId + "/offers/" + offerId + "/accept",
        Map.of(), seller.account().token());
    assertThat(detail.get("listing").get("priceCzk").decimalValue()).isEqualByComparingTo("1500");
    assertThat(detail.get("listing").get("status").asText()).isEqualTo("active");
    assertThat(detail.get("transaction").get("status").asText()).isEqualTo("reserved");
    assertThat(detail.get("transaction").get("buyerId").asLong()).isEqualTo(buyer.id());
    assertThat(detail.get("transaction").get("priceCzk").decimalValue()).isEqualByComparingTo("1500");

    // inzerát zůstává aktivní a veřejně viditelný, jen je označený jako rezervovaný
    JsonNode listing = get("/listings/" + seller.listingId(), null);
    assertThat(listing.get("status").asText()).isEqualTo("active");
    assertThat(listing.get("priceCzk").decimalValue()).isEqualByComparingTo("1500");
    assertThat(listing.get("reserved").asBoolean()).isTrue();
    // prodejce vidí, komu je rezervováno
    JsonNode sellerListing = get("/listings/" + seller.listingId(), seller.account().token());
    assertThat(sellerListing.get("reservedBuyerId").asLong()).isEqualTo(buyer.id());
    assertThat(sellerListing.get("reservedBuyerName").asText()).isNotBlank();

    // historie obsahuje přijatou nabídku i systémovou zprávu
    JsonNode messages = get("/chat/conversations/" + convId + "/messages", buyer.token()).get("data");
    boolean acceptedOffer = false;
    boolean systemAccepted = false;
    for (JsonNode m : messages) {
      if (m.get("id").asLong() == offerId && "accepted".equals(m.get("offerStatus").asText())) {
        acceptedOffer = true;
      }
      if ("system".equals(m.get("kind").asText())
          && m.get("bodyText").asText().contains("Přijata nabídka")) {
        systemAccepted = true;
      }
    }
    assertThat(acceptedOffer).isTrue();
    assertThat(systemAccepted).isTrue();

    // opakované přijetí už není možné
    assertThat(exchange(HttpMethod.POST,
        "/chat/conversations/" + convId + "/offers/" + offerId + "/accept", Map.of(), seller.account().token())
        .getStatusCode().value()).isEqualTo(409);
  }

  @Test
  void buyerReservationIsShownOnMainPageOnlyAfterSellerConfirmation() {
    Seller seller = sellerWithListing("confirm-seller@t.cz", 1400);
    Account buyer = registerAccount("confirm-buyer@t.cz", "private");

    // buyer click "Koupit nyní" → reservation awaits seller confirmation
    post("/transactions", Map.of("listingId", seller.listingId()), buyer.token());
    JsonNode afterBuyer = get("/listings/search?q=confirm-seller", buyer.token());
    JsonNode found = null;
    for (JsonNode row : afterBuyer.get("data")) {
      if (row.get("id").asLong() == seller.listingId()) found = row;
    }
    assertThat(found).isNotNull();
    assertThat(found.get("reserved").asBoolean()).isFalse();

    // seller confirms by assigning the reservation to the buyer in chat
    long convId = post("/chat/conversations", Map.of("listingId", seller.listingId()), buyer.token())
        .get("id").asLong();
    post("/chat/conversations/" + convId + "/reserve", Map.of(), seller.account().token());

    JsonNode afterSeller = get("/listings/search?q=confirm-seller", null);
    JsonNode confirmed = null;
    for (JsonNode row : afterSeller.get("data")) {
      if (row.get("id").asLong() == seller.listingId()) confirmed = row;
    }
    assertThat(confirmed).isNotNull();
    assertThat(confirmed.get("reserved").asBoolean()).isTrue();
  }

  @Test
  void sellerCanReassignReservationToChosenBuyer() {
    Seller seller = sellerWithListing("reassign-seller@t.cz", 3000);
    Account buyer1 = registerAccount("reassign-buyer1@t.cz", "private");
    Account buyer2 = registerAccount("reassign-buyer2@t.cz", "private");

    long tx1 = post("/transactions", Map.of("listingId", seller.listingId()), buyer1.token())
        .get("id").asLong();
    long conv2 = post("/chat/conversations", Map.of("listingId", seller.listingId()), buyer2.token())
        .get("id").asLong();

    // kupující 2 nemůže sám rezervovat, protože už je rezervováno pro 1
    assertThat(exchange(HttpMethod.POST, "/transactions", Map.of("listingId", seller.listingId()),
        buyer2.token()).getStatusCode().value()).isEqualTo(409);

    JsonNode detail = post("/chat/conversations/" + conv2 + "/reserve", Map.of(), seller.account().token());
    assertThat(detail.get("transaction").get("buyerId").asLong()).isEqualTo(buyer2.id());
    assertThat(detail.get("transaction").get("status").asText()).isEqualTo("reserved");

    // stará rezervace se zrušila, inzerát zůstal aktivní
    JsonNode buyer1Mine = get("/transactions/mine?role=buyer", buyer1.token()).get("data");
    assertThat(buyer1Mine.get(0).get("id").asLong()).isEqualTo(tx1);
    assertThat(buyer1Mine.get(0).get("status").asText()).isEqualTo("cancelled");
    assertThat(get("/listings/" + seller.listingId(), null).get("status").asText()).isEqualTo("active");
  }

  @Test
  void sellerCanReviewBuyerAndRatingsAreSeparated() {
    Seller seller = sellerWithListing("rate-seller@t.cz", 1000);
    Account buyer = registerAccount("rate-buyer@t.cz", "private");
    long txId = post("/transactions", Map.of("listingId", seller.listingId()), buyer.token())
        .get("id").asLong();
    post("/transactions/" + txId + "/complete", null, seller.account().token());

    post("/transactions/" + txId + "/review", Map.of("rating", 5, "text", "Výborný prodejce"), buyer.token());
    post("/transactions/" + txId + "/review", Map.of("rating", 4, "text", "Výborný kupující"), seller.account().token());

    JsonNode sellerRating = get("/users/" + seller.account().id() + "/rating", null);
    assertThat(sellerRating.get("sellerAverage").asDouble()).isEqualTo(5.0);
    assertThat(sellerRating.get("sellerCount").asLong()).isEqualTo(1L);
    assertThat(sellerRating.get("buyerCount").asLong()).isEqualTo(0L);

    JsonNode buyerRating = get("/users/" + buyer.id() + "/rating", null);
    assertThat(buyerRating.get("buyerAverage").asDouble()).isEqualTo(4.0);
    assertThat(buyerRating.get("buyerCount").asLong()).isEqualTo(1L);
    assertThat(buyerRating.get("sellerCount").asLong()).isEqualTo(0L);

    assertThat(get("/users/" + buyer.id() + "/reviews?role=buyer", null).get("data")).hasSize(1);
    assertThat(get("/users/" + buyer.id() + "/reviews?role=seller", null).get("data")).isEmpty();
    assertThat(get("/users/" + seller.account().id() + "/reviews?role=seller", null).get("data")).hasSize(1);
  }

  @Test
  void adminCanInspectReportedChatDetail() {
    Seller seller = sellerWithListing("report-seller@t.cz", 500);
    Account buyer = registerAccount("report-buyer@t.cz", "private");
    long convId = post("/chat/conversations", Map.of("listingId", seller.listingId()), buyer.token())
        .get("id").asLong();
    post("/chat/messages", Map.of("conversationId", convId, "bodyText", "Toto je sporná zpráva"), buyer.token());

    long reportId = post("/moderation/reports", Map.of(
        "targetType", "chat", "targetId", convId, "reason", "nevhodné chování"), buyer.token())
        .get("id").asLong();

    // běžný uživatel detail hlášení nevidí
    assertThat(exchange(HttpMethod.GET, "/admin/moderation/reports/" + reportId, null, buyer.token())
        .getStatusCode().value()).isEqualTo(403);

    String admin = adminAccount().token();
    JsonNode detail = get("/admin/moderation/reports/" + reportId, admin);
    assertThat(detail.get("report").get("targetType").asText()).isEqualTo("chat");
    JsonNode target = detail.get("target");
    assertThat(target.get("buyerName").asText()).isEqualTo("Uživatel private");
    assertThat(target.get("messages")).hasSize(1);
    assertThat(target.get("messages").get(0).get("bodyText").asText()).isEqualTo("Toto je sporná zpráva");

    // i po skrytí konverzace zůstává přepis pro administrátora dohledatelný
    post("/admin/moderation/" + reportId + "/remove", Map.of(), admin);
    JsonNode afterRemove = get("/admin/moderation/reports/" + reportId, admin);
    assertThat(afterRemove.get("target").get("hiddenAt").isNull()).isFalse();
    assertThat(afterRemove.get("target").get("messages")).hasSize(1);
  }
}
