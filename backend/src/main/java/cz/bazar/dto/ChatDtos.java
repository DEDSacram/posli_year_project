package cz.bazar.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** DTO chatu: konverzace, zprávy, nabídky ceny a rezervace v kontextu chatu. */
public class ChatDtos {

  public record ConversationCreateRequest(@NotNull Long listingId) {}

  /** Zpráva; pokud je vyplněná `offerPriceCzk`, jde o strukturovanou nabídku ceny. */
  public record MessageCreateRequest(
      @NotNull Long conversationId,
      @Size(max = 8192) String bodyText,
      @DecimalMin("0.01") @DecimalMax("100000000.00") @Digits(integer = 9, fraction = 2)
      BigDecimal offerPriceCzk) {}

  /** Zpráva v historii konverzace a v realtime událostech. */
  public record MessageResponse(
      Long id, Long conversationId, Long senderId, String bodyText, OffsetDateTime sentAt,
      String kind, BigDecimal offerPriceCzk, String offerStatus, OffsetDateTime offerAcceptedAt) {}

  /** Poslední zpráva v souhrnu konverzací (lehčí tvar bez conversationId/offerAcceptedAt). */
  public record LastMessageResponse(
      Long id, Long senderId, String bodyText, OffsetDateTime sentAt,
      String kind, BigDecimal offerPriceCzk, String offerStatus) {}

  /** Konverzace v jednoduchém seznamu GET /chat/conversations. */
  public record ConversationResponse(
      Long id, Long listingId, Long buyerId, Long sellerId, OffsetDateTime createdAt) {}

  /** Výsledek POST /chat/conversations — bez createdAt (tvar jako dřív). */
  public record ConversationCreatedResponse(Long id, Long listingId, Long buyerId, Long sellerId) {}

  /** Souhrn konverzace pro polling: poslední zpráva + název protistrany a inzerátu. */
  public record ConversationPollResponse(
      Long conversationId, Long listingId, String listingTitle, Long buyerId, Long sellerId,
      Long otherUserId, String otherDisplayName, LastMessageResponse lastMessage) {}

  /** Protistrana v detailu konverzace. */
  public record ChatUserDto(Long id, String displayName, String sellerType) {}

  /** Inzerát v detailu konverzace (aktuální cena/stav). */
  public record ChatListingDto(
      Long id, String title, BigDecimal priceCzk, String status, String city,
      Long sellerId, String sellerType,
      @JsonInclude(JsonInclude.Include.NON_NULL) String reservedBuyerName) {}

  /** Kompaktní souhrn rezervace pro chat. buyerId chybí u cizí aktivní rezervace
   *  v detailu konverzace (ochrana soukromí kupujícího) — proto NON_NULL. */
  public record ReservationSummaryResponse(
      Long id, Long listingId,
      @JsonInclude(JsonInclude.Include.NON_NULL) Long buyerId,
      Long sellerId, BigDecimal priceCzk, String status, OffsetDateTime createdAt,
      boolean confirmed, OffsetDateTime confirmedAt, OffsetDateTime expiresAt) {

    /** Kopie se skrytým buyerId — cizí aktivní rezervace v detailu konverzace. */
    public ReservationSummaryResponse withHiddenBuyer() {
      return new ReservationSummaryResponse(id, listingId, null, sellerId, priceCzk, status,
          createdAt, confirmed, confirmedAt, expiresAt);
    }
  }

  /** Akce nad rezervací počítané serverem pro přihlášeného uživatele. */
  public record ReservationActionsResponse(
      boolean canConfirmReservation, boolean canConfirmSale, boolean canCancelReservation) {}

  /**
   * Plná rezervace (výpis, potvrzení, zrušení). `created` se do JSON dostává
   * jen z POST /reservations (klient podle něj posílá úvodní zprávu) — NON_NULL.
   */
  public record ReservationResponse(
      Long id, Long listingId, String listingTitle, Long buyerId, Long sellerId,
      BigDecimal priceCzk, String status, String sellerType, OffsetDateTime createdAt,
      boolean confirmed, OffsetDateTime confirmedAt, OffsetDateTime expiresAt, OffsetDateTime closedAt,
      String role,
      @JsonInclude(JsonInclude.Include.NON_NULL) Boolean created) {

    /** Kopie s příznakem „vznikla nově“ (POST /reservations). */
    public ReservationResponse withCreated(boolean created) {
      return new ReservationResponse(id, listingId, listingTitle, buyerId, sellerId, priceCzk,
          status, sellerType, createdAt, confirmed, confirmedAt, expiresAt, closedAt, role, created);
    }
  }

  /**
   * Detail konverzace. `transaction` bývá {@link TransactionDtos.TransactionSummaryResponse},
   * ale acceptOffer/reserveForBuyer sem přepisují souhrn rezervace
   * ({@link ReservationSummaryResponse}) — tvar se liší, proto Object.
   * acceptedMessageId/rejectedMessageId doplňují accept/reject nabídky.
   */
  public record ConversationDetailResponse(
      Long id, Long listingId, Long buyerId, Long sellerId, OffsetDateTime createdAt, String role,
      @JsonInclude(JsonInclude.Include.NON_NULL) ChatUserDto otherUser,
      @JsonInclude(JsonInclude.Include.NON_NULL) ChatListingDto listing,
      ReservationSummaryResponse activeReservation,
      ReservationActionsResponse reservationActions,
      Object transaction,
      @JsonInclude(JsonInclude.Include.NON_NULL) Long acceptedMessageId,
      @JsonInclude(JsonInclude.Include.NON_NULL) Long rejectedMessageId) {

    /** Kopie detailu po rozhodnutí o nabídce: doplní id přijaté/zamítnuté zprávy
     *  a nepovinně přepíše obchod (při přijetí/ruční rezervaci sem jde souhrn rezervace). */
    public ConversationDetailResponse withOfferResult(Long acceptedMessageId, Long rejectedMessageId,
                                                      Object transaction) {
      return new ConversationDetailResponse(id, listingId, buyerId, sellerId, createdAt, role,
          otherUser, listing, activeReservation, reservationActions,
          transaction != null ? transaction : this.transaction,
          acceptedMessageId != null ? acceptedMessageId : this.acceptedMessageId,
          rejectedMessageId != null ? rejectedMessageId : this.rejectedMessageId);
    }
  }

  /** Počet zájemců o inzerát (veřejný sociální důkaz). */
  public record InterestResponse(Long listingId, long interestCount) {}
}
