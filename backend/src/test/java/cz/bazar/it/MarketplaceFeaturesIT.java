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
    assertThat(detail.get("transaction").get("status").asText()).isEqualTo("confirmed");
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
  void sellerRejectsOfferWithoutChangingPriceAndCanRejectInactiveListingOffer() {
    Seller seller = sellerWithListing("reject-seller@t.cz", 2000);
    Account buyer = registerAccount("reject-buyer@t.cz", "private");
    long convId = post("/chat/conversations", Map.of("listingId", seller.listingId()), buyer.token())
        .get("id").asLong();
    long firstOfferId = post("/chat/messages", Map.of(
        "conversationId", convId, "bodyText", "Nabízím 1500 Kč", "offerPriceCzk", 1500), buyer.token())
        .get("id").asLong();

    // kupující ani jiný uživatel nabídku zamítnout nesmí
    assertThat(exchange(HttpMethod.POST,
        "/chat/conversations/" + convId + "/offers/" + firstOfferId + "/reject", Map.of(), buyer.token())
        .getStatusCode().value()).isEqualTo(403);

    JsonNode detail = post("/chat/conversations/" + convId + "/offers/" + firstOfferId + "/reject",
        Map.of(), seller.account().token());
    assertThat(detail.get("rejectedMessageId").asLong()).isEqualTo(firstOfferId);
    assertThat(detail.get("listing").get("priceCzk").decimalValue()).isEqualByComparingTo("2000");
    assertThat(detail.get("listing").get("status").asText()).isEqualTo("active");
    assertThat(detail.get("transaction") == null || detail.get("transaction").isNull()).isTrue();

    JsonNode messages = get("/chat/conversations/" + convId + "/messages", buyer.token()).get("data");
    boolean rejectedOffer = false;
    boolean systemRejected = false;
    for (JsonNode m : messages) {
      if (m.get("id").asLong() == firstOfferId && "rejected".equals(m.get("offerStatus").asText())) {
        rejectedOffer = true;
      }
      if ("system".equals(m.get("kind").asText())
          && m.get("bodyText").asText().contains("Zamítnuta nabídka")) {
        systemRejected = true;
      }
    }
    assertThat(rejectedOffer).isTrue();
    assertThat(systemRejected).isTrue();

    // už rozhodnutou nabídku nelze znovu zamítnout ani přijmout
    assertThat(exchange(HttpMethod.POST,
        "/chat/conversations/" + convId + "/offers/" + firstOfferId + "/reject", Map.of(), seller.account().token())
        .getStatusCode().value()).isEqualTo(409);
    assertThat(exchange(HttpMethod.POST,
        "/chat/conversations/" + convId + "/offers/" + firstOfferId + "/accept", Map.of(), seller.account().token())
        .getStatusCode().value()).isEqualTo(409);

    // odmítnout lze i nabídku u inzerátu, který mezitím přestal být aktivní
    long secondOfferId = post("/chat/messages", Map.of(
        "conversationId", convId, "bodyText", "Nabízím 1300 Kč", "offerPriceCzk", 1300), buyer.token())
        .get("id").asLong();
    assertThat(exchange(HttpMethod.DELETE, "/listings/" + seller.listingId(), null,
        seller.account().token()).getStatusCode().value()).isEqualTo(200);
    JsonNode afterInactive = post("/chat/conversations/" + convId + "/offers/" + secondOfferId + "/reject",
        Map.of(), seller.account().token());
    assertThat(afterInactive.get("rejectedMessageId").asLong()).isEqualTo(secondOfferId);
    assertThat(afterInactive.get("listing").get("status").asText()).isEqualTo("deleted");
    assertThat(afterInactive.get("listing").get("priceCzk").decimalValue()).isEqualByComparingTo("2000");
  }

  @Test
  void buyerReservationIsShownOnMainPageOnlyAfterSellerConfirmation() {
    Seller seller = sellerWithListing("confirm-seller@t.cz", 1400);
    Account buyer = registerAccount("confirm-buyer@t.cz", "private");

    // buyer click "Koupit nyní" → reservation awaits seller confirmation
    JsonNode firstReservation = post("/reservations", Map.of("listingId", seller.listingId()), buyer.token());
    assertThat(firstReservation.get("created").asBoolean()).isTrue();
    JsonNode repeatedReservation = post("/reservations", Map.of("listingId", seller.listingId()), buyer.token());
    assertThat(repeatedReservation.get("created").asBoolean()).isFalse();
    assertThat(repeatedReservation.get("id").asLong()).isEqualTo(firstReservation.get("id").asLong());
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

    // chat nabízí prodejci potvrzení prodeje a zrušení, kupci jen zrušení vlastní rezervace
    JsonNode sellerDetail = get("/chat/conversations/" + convId, seller.account().token());
    JsonNode reservation = sellerDetail.get("activeReservation");
    assertThat(sellerDetail.get("reservationActions").get("canConfirmSale").asBoolean()).isTrue();
    assertThat(sellerDetail.get("reservationActions").get("canCancelReservation").asBoolean()).isTrue();
    JsonNode buyerDetail = get("/chat/conversations/" + convId, buyer.token());
    assertThat(buyerDetail.get("reservationActions").get("canConfirmSale").asBoolean()).isFalse();
    assertThat(buyerDetail.get("reservationActions").get("canCancelReservation").asBoolean()).isTrue();

    // potvrzení prodeje z chatu je stejný endpoint jako v Moje obchody
    JsonNode completed = post("/reservations/" + reservation.get("id").asLong() + "/complete", Map.of(),
        seller.account().token());
    assertThat(completed.get("status").asText()).isEqualTo("completed");
    JsonNode completedDetail = get("/chat/conversations/" + convId, seller.account().token());
    assertThat(completedDetail.get("transaction").get("status").asText()).isEqualTo("completed");
    assertThat(completedDetail.get("reservationActions").get("canConfirmSale").asBoolean()).isFalse();
    assertThat(completedDetail.get("reservationActions").get("canCancelReservation").asBoolean()).isFalse();
  }

  @Test
  void reservedBuyerIdentityIsExposedOnlyToSellerAndThatBuyer() {
    Seller seller = sellerWithListing("privacy-seller@t.cz", 1000);
    Account buyer1 = registerAccount("privacy-buyer1@t.cz", "private");
    Account buyer2 = registerAccount("privacy-buyer2@t.cz", "private");
    long conv1 = post("/chat/conversations", Map.of("listingId", seller.listingId()), buyer1.token())
        .get("id").asLong();
    post("/reservations", Map.of("listingId", seller.listingId()), buyer1.token());
    post("/chat/conversations/" + conv1 + "/reserve", Map.of(), seller.account().token());

    // veřejný výpis, cizí kupující i oblíbené neprozradí identitu rezervovaného kupujícího
    JsonNode anonymous = get("/listings/" + seller.listingId(), null);
    assertThat(anonymous.get("reserved").asBoolean()).isTrue();
    assertThat(anonymous.has("reservedBuyerId")).isFalse();
    assertThat(anonymous.has("reservedBuyerName")).isFalse();
    assertThat(anonymous.get("reservedForMe").asBoolean()).isFalse();

    JsonNode otherListing = get("/listings/" + seller.listingId(), buyer2.token());
    assertThat(otherListing.has("reservedBuyerId")).isFalse();
    assertThat(otherListing.has("reservedBuyerName")).isFalse();
    assertThat(otherListing.get("reservedForMe").asBoolean()).isFalse();

    JsonNode search = get("/listings/search?q=privacy-seller", buyer2.token());
    JsonNode found = null;
    for (JsonNode row : search.get("data")) {
      if (row.get("id").asLong() == seller.listingId()) found = row;
    }
    assertThat(found).isNotNull();
    assertThat(found.has("reservedBuyerId")).isFalse();
    assertThat(found.has("reservedBuyerName")).isFalse();

    post("/favorites/" + seller.listingId(), null, buyer2.token());
    JsonNode favorite = get("/favorites/mine", buyer2.token()).get("data").get(0);
    assertThat(favorite.has("reservedBuyerId")).isFalse();
    assertThat(favorite.has("reservedBuyerName")).isFalse();

    // cizí konverzace nesmí prozradit ani ID rezervovaného kupujícího (přes které lze dohledat jméno)
    long conv2 = post("/chat/conversations", Map.of("listingId", seller.listingId()), buyer2.token())
        .get("id").asLong();
    JsonNode otherDetail = get("/chat/conversations/" + conv2, buyer2.token());
    assertThat(otherDetail.get("listing").has("reservedBuyerName")).isFalse();
    assertThat(otherDetail.get("activeReservation")).isNotNull();
    assertThat(otherDetail.get("activeReservation").has("buyerId")).isFalse();

    // prodejce a rezervovaný kupující vidí povolené údaje
    JsonNode sellerListing = get("/listings/" + seller.listingId(), seller.account().token());
    assertThat(sellerListing.get("reservedBuyerId").asLong()).isEqualTo(buyer1.id());
    assertThat(sellerListing.get("reservedBuyerName").asText()).isNotBlank();
    JsonNode sellerDetail = get("/chat/conversations/" + conv1, seller.account().token());
    assertThat(sellerDetail.get("listing").get("reservedBuyerName").asText()).isNotBlank();
    assertThat(sellerDetail.get("activeReservation").get("buyerId").asLong()).isEqualTo(buyer1.id());

    JsonNode buyerListing = get("/listings/" + seller.listingId(), buyer1.token());
    assertThat(buyerListing.get("reservedForMe").asBoolean()).isTrue();
    assertThat(buyerListing.has("reservedBuyerName")).isFalse();
    JsonNode buyerDetail = get("/chat/conversations/" + conv1, buyer1.token());
    assertThat(buyerDetail.get("listing").has("reservedBuyerName")).isFalse();
    assertThat(buyerDetail.get("activeReservation").get("buyerId").asLong()).isEqualTo(buyer1.id());
  }

  @Test
  void sellerCanReassignReservationToChosenBuyer() {
    Seller seller = sellerWithListing("reassign-seller@t.cz", 3000);
    Account buyer1 = registerAccount("reassign-buyer1@t.cz", "private");
    Account buyer2 = registerAccount("reassign-buyer2@t.cz", "private");

    long res1 = post("/reservations", Map.of("listingId", seller.listingId()), buyer1.token())
        .get("id").asLong();
    long conv2 = post("/chat/conversations", Map.of("listingId", seller.listingId()), buyer2.token())
        .get("id").asLong();

    // kupující 2 může sám vytvořit pending rezervaci, dokud není žádná potvrzená
    JsonNode res2 = post("/reservations", Map.of("listingId", seller.listingId()), buyer2.token());
    assertThat(res2.get("status").asText()).isEqualTo("pending");

    JsonNode detail = post("/chat/conversations/" + conv2 + "/reserve", Map.of(), seller.account().token());
    assertThat(detail.get("transaction").get("buyerId").asLong()).isEqualTo(buyer2.id());
    assertThat(detail.get("transaction").get("status").asText()).isEqualTo("confirmed");

    // stará rezervace se zrušila (zmizela z aktivních), inzerát zůstal aktivní
    assertThat(get("/reservations/mine?role=buyer", buyer1.token()).get("data")).isEmpty();
    assertThat(get("/listings/" + seller.listingId(), null).get("status").asText()).isEqualTo("active");
  }

  @Test
  void sellerCanReviewBuyerAndRatingsAreSeparated() {
    Seller seller = sellerWithListing("rate-seller@t.cz", 1000);
    Account buyer = registerAccount("rate-buyer@t.cz", "private");
    long resId = post("/reservations", Map.of("listingId", seller.listingId()), buyer.token())
        .get("id").asLong();
    post("/reservations/" + resId + "/confirm", null, seller.account().token());
    long txId = post("/reservations/" + resId + "/complete", null, seller.account().token())
        .get("id").asLong();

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
