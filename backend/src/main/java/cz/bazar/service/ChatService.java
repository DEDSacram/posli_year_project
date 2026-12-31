package cz.bazar.service;

import cz.bazar.domain.*;
import cz.bazar.dto.ChatDtos.*;
import cz.bazar.dto.CommonDtos.Page;
import cz.bazar.dto.TransactionDtos.TransactionSummaryResponse;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.*;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.RateLimitProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ChatService {
  private final ConversationRepository conversations;
  private final ChatMessageRepository messages;
  private final ListingRepository listings;
  private final CurrentUserService current;
  private final ApiRateLimiter rateLimiter;
  private final RateLimitProperties limits;
  private final IntegrityTxOps txOps;
  private final UserRepository users;
  private final ListingService listingService;
  private final ReservationService reservationService;
  private final SaleTransactionRepository transactions;
  private final ReservationRepository reservations;
  private final RealtimeService realtime;

  @Transactional
  public Conversation getOrCreate(Long listingId) {
    User me = current.require();
    Listing l = listings.findById(listingId)
        .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (l.getSellerId().equals(me.getId()))
      throw ApiException.badRequest("OWN_LISTING", "Vlastní inzerát nepotřebuje konverzaci.");
    var existing = conversations.findByBuyerIdAndSellerIdAndListingId(me.getId(), l.getSellerId(), listingId);
    if (existing.isPresent()) {
      if (existing.get().getHiddenAt() != null) {
        throw ApiException.conflict("CONVERSATION_HIDDEN", "Konverzace byla moderátorem odstraněna.");
      }
      return existing.get();
    }
    if (!"active".equals(l.getStatus())) {
      throw ApiException.conflict("LISTING_NOT_ACTIVE", "Konverzaci lze nově založit jen k aktivnímu inzerátu.");
    }
    Conversation c = new Conversation();
    c.setListingId(listingId);
    c.setBuyerId(me.getId());
    c.setSellerId(l.getSellerId());
    c.setCreatedAt(OffsetDateTime.now());
    try {
      // Vložení ve vlastní transakci — porušení unikátního indexu při flush
      // se zachytí tady a načteme vítězný řádek ze závodu.
      return txOps.insertConversation(c);
    } catch (DataIntegrityViolationException e) {
      return conversations.findByBuyerIdAndSellerIdAndListingId(me.getId(), l.getSellerId(), listingId)
          .orElseThrow(() -> e);
    }
  }

  @Transactional
  public ChatMessage send(MessageCreateRequest r) {
    User me = current.require();
    rateLimiter.check("chat:" + me.getId(), limits.getChat(), "Příliš mnoho zpráv. Zpomalte prosím.");
    boolean isOffer = r.offerPriceCzk() != null;
    String body = r.bodyText() == null ? "" : r.bodyText();
    if (!isOffer && body.isBlank())
      throw ApiException.badRequest("EMPTY_MESSAGE", "Zpráva je prázdná.");
    if (body.length() > 8192)
      throw ApiException.badRequest("MESSAGE_TOO_LONG", "Zpráva je delší než 8 KB.");
    if (isOffer) {
      rateLimiter.check("offer:" + me.getId(), limits.getOffer(),
          "Příliš mnoho cenových nabídek. Zkuste to později.");
    }
    Conversation c = conversations.findById(r.conversationId())
        .orElseThrow(() -> ApiException.notFound("CONVERSATION_NOT_FOUND", "Konverzace nenalezena."));
    if (!c.getBuyerId().equals(me.getId()) && !c.getSellerId().equals(me.getId()))
      throw ApiException.forbidden("NOT_PARTICIPANT", "Nejste účastníkem konverzace.");
    if (c.getHiddenAt() != null) {
      throw ApiException.conflict("CONVERSATION_HIDDEN", "Konverzace byla moderátorem odstraněna.");
    }
    ChatMessage m = new ChatMessage();
    m.setConversationId(c.getId());
    m.setSenderId(me.getId());
    if (isOffer) {
      BigDecimal price = PriceRules.normalize(r.offerPriceCzk());
      m.setKind(ChatMessage.KIND_OFFER);
      m.setOfferPriceCzk(price);
      m.setOfferStatus(ChatMessage.OFFER_PENDING);
      m.setBodyText(body.isBlank() ? "Nabídka ceny: " + PriceRules.display(price) : body);
    } else {
      m.setKind(ChatMessage.KIND_USER);
      m.setBodyText(body); // plaintext na serveru kvuli moderaci (TLS na transportu)
    }
    m.setSentAt(OffsetDateTime.now());
    ChatMessage saved = messages.save(m);
    List<Long> participants = participants(c);
    realtime.sendToUsersAfterCommit(participants, "chat_message",
        Map.of("message", messageResponse(saved)));
    realtime.sendToUsersAfterCommit(participants, "conversation_changed",
        Map.of("conversationId", c.getId()));
    return saved;
  }

  public static MessageResponse messageResponse(ChatMessage m) {
    return new MessageResponse(m.getId(), m.getConversationId(), m.getSenderId(), m.getBodyText(),
        m.getSentAt(), m.getKind() == null ? ChatMessage.KIND_USER : m.getKind(),
        m.getOfferPriceCzk() == null ? null : m.getOfferPriceCzk().setScale(PriceRules.SCALE),
        m.getOfferStatus(), m.getOfferAcceptedAt());
  }

  public Page<MessageResponse> history(Long conversationId, Long cursor, int limit) {
    User me = current.require();
    limit = Math.min(Math.max(limit, 1), 50);
    Conversation c = conversations.findById(conversationId)
        .orElseThrow(() -> ApiException.notFound("CONVERSATION_NOT_FOUND", "Konverzace nenalezena."));
    requireParticipant(c, me);
    if (c.getHiddenAt() != null) {
      throw ApiException.notFound("CONVERSATION_NOT_FOUND", "Konverzace nenalezena.");
    }
    List<ChatMessage> rows = cursor == null
        ? messages.findByConversationIdOrderByIdDesc(conversationId, PageRequest.of(0, limit + 1))
        : messages.findByConversationIdAndIdLessThanOrderByIdDesc(conversationId, cursor, PageRequest.of(0, limit + 1));
    String next = null;
    List<ChatMessage> page = rows;
    if (rows.size() > limit) {
      page = rows.subList(0, limit);
      next = String.valueOf(page.get(page.size() - 1).getId());
    }
    return new Page<>(page.stream().map(ChatService::messageResponse).toList(), next);
  }

  /**
   * Detail konverzace pro chat: protistrana, inzerát (aktuální cena/stav),
   * poslední obchod mezi tímto kupcem a prodejcem a případná aktivní rezervace.
   */
  @Transactional(readOnly = true)
  public ConversationDetailResponse conversationDetail(Long conversationId) {
    User me = current.require();
    Conversation c = conversations.findById(conversationId)
        .orElseThrow(() -> ApiException.notFound("CONVERSATION_NOT_FOUND", "Konverzace nenalezena."));
    requireParticipant(c, me);
    if (c.getHiddenAt() != null) {
      throw ApiException.notFound("CONVERSATION_NOT_FOUND", "Konverzace nenalezena.");
    }
    boolean iAmBuyer = c.getBuyerId().equals(me.getId());
    Long otherId = iAmBuyer ? c.getSellerId() : c.getBuyerId();

    // Protistrana bývá vždy; když smazaná, key se vynechá (NON_NULL).
    ChatUserDto otherUser = users.findById(otherId)
        .map(u -> new ChatUserDto(u.getId(), u.getDisplayName(), u.getSellerType()))
        .orElse(null);
    List<Reservation> activeReservations = reservations.findByListingIdAndStatusIn(
        c.getListingId(), ReservationService.ACTIVE);
    Reservation activeReservation = activeReservations.stream()
        .filter(r -> r.getBuyerId().equals(c.getBuyerId()))
        .findFirst()
        .or(() -> activeReservations.stream()
            .filter(r -> Reservation.CONFIRMED.equals(r.getStatus()))
            .findFirst())
        .orElse(activeReservations.isEmpty() ? null : activeReservations.get(0));
    Listing l = listings.findById(c.getListingId()).orElse(null);
    ChatListingDto listingDto = null;
    if (l != null) {
      // Jméno rezervujícího kupujícího vidí jen vlastník inzerátu.
      String reservedBuyerName = null;
      if (l.getSellerId().equals(me.getId()) && activeReservation != null) {
        reservedBuyerName = users.findById(activeReservation.getBuyerId())
            .map(User::getDisplayName).orElse(null);
      }
      listingDto = new ChatListingDto(l.getId(), l.getTitle(),
          l.getPriceCzk() == null ? null : l.getPriceCzk().setScale(PriceRules.SCALE),
          l.getStatus(), l.getCity(), l.getSellerId(), l.getSellerTypeSnapshot(), reservedBuyerName);
    }
    ReservationSummaryResponse activeDto = null;
    if (activeReservation != null) {
      activeDto = reservationService.summary(activeReservation);
      // Cizí rezervace nesmí jinému zájemci prozradit ID (a přes veřejný profil ani jméno) kupujícího.
      if (iAmBuyer && !activeReservation.getBuyerId().equals(me.getId())) {
        activeDto = activeDto.withHiddenBuyer();
      }
    }
    // Akce nad rezervací počítá server pro přihlášeného uživatele; klienti je jen zobrazují.
    boolean reservationForConversation = activeReservation != null
        && activeReservation.getBuyerId().equals(c.getBuyerId())
        && activeReservation.getSellerId().equals(c.getSellerId());
    boolean listingActive = l != null && "active".equals(l.getStatus());
    boolean reservationConfirmed = activeReservation != null
        && Reservation.CONFIRMED.equals(activeReservation.getStatus());
    ReservationActionsResponse reservationActions = new ReservationActionsResponse(
        !iAmBuyer && reservationForConversation && listingActive && !reservationConfirmed,
        !iAmBuyer && reservationForConversation && listingActive && reservationConfirmed,
        reservationForConversation && ReservationService.ACTIVE.contains(activeReservation.getStatus()));
    List<SaleTransaction> txs = transactions.findByListingIdAndBuyerIdOrderByIdDesc(
        c.getListingId(), c.getBuyerId(), PageRequest.of(0, 20));
    SaleTransaction relevant = txs.stream().filter(tx -> "completed".equals(tx.getStatus())).findFirst()
        .or(() -> txs.stream().filter(tx -> "withdrawn".equals(tx.getStatus())).findFirst())
        .orElse(txs.isEmpty() ? null : txs.get(0));
    return new ConversationDetailResponse(c.getId(), c.getListingId(), c.getBuyerId(), c.getSellerId(),
        c.getCreatedAt(), iAmBuyer ? "buyer" : "seller", otherUser, listingDto, activeDto,
        reservationActions, relevant == null ? null : transactionSummary(relevant), null, null);
  }

  private static TransactionSummaryResponse transactionSummary(SaleTransaction t) {
    return new TransactionSummaryResponse(t.getId(), t.getListingId(), t.getBuyerId(), t.getSellerId(),
        t.getPriceCzk() == null ? null : t.getPriceCzk().setScale(PriceRules.SCALE),
        t.getStatus(), t.getCompletedAt(), t.getWithdrawnAt(),
        t.getConfirmedAt() != null, t.getConfirmedAt());
  }

  private ChatMessage requirePendingOffer(Conversation c, Long messageId) {
    ChatMessage offer = messages.findById(messageId)
        .orElseThrow(() -> ApiException.notFound("MESSAGE_NOT_FOUND", "Zpráva nenalezena."));
    if (!offer.getConversationId().equals(c.getId()))
      throw ApiException.badRequest("MESSAGE_MISMATCH", "Zpráva nepatří do této konverzace.");
    if (!ChatMessage.KIND_OFFER.equals(offer.getKind()) || offer.getOfferPriceCzk() == null)
      throw ApiException.badRequest("NOT_AN_OFFER", "Zpráva není cenová nabídka.");
    if (!ChatMessage.OFFER_PENDING.equals(offer.getOfferStatus()))
      throw ApiException.conflict("OFFER_ALREADY_RESOLVED", "O této nabídce už bylo rozhodnuto.");
    return offer;
  }

  /**
   * Prodejce zamítne cenovou nabídku z chatu. Cena inzerátu ani rezervace se
   * nemění; odmítnout lze i nabídku u inzerátu, který už není aktivní.
   */
  @Transactional
  public ConversationDetailResponse rejectOffer(Long conversationId, Long messageId) {
    User me = current.require();
    Conversation c = conversations.findById(conversationId)
        .orElseThrow(() -> ApiException.notFound("CONVERSATION_NOT_FOUND", "Konverzace nenalezena."));
    requireParticipant(c, me);
    if (!c.getSellerId().equals(me.getId()))
      throw ApiException.forbidden("ONLY_SELLER", "Nabídku může zamítnout jen prodejce.");
    if (c.getHiddenAt() != null)
      throw ApiException.conflict("CONVERSATION_HIDDEN", "Konverzace byla moderátorem odstraněna.");
    ChatMessage offer = requirePendingOffer(c, messageId);
    offer.setOfferStatus(ChatMessage.OFFER_REJECTED);
    messages.save(offer);
    BigDecimal offered = PriceRules.normalize(offer.getOfferPriceCzk());
    appendSystemMessage(c, me.getId(),
        "Zamítnuta nabídka " + PriceRules.display(offered) + ".");
    return conversationDetail(conversationId).withOfferResult(null, offer.getId(), null);
  }

  /**
   * Prodejce přijme cenovou nabídku z chatu: změní cenu inzerátu na nabízenou,
   * přiřadí rezervaci tomuto kupci (případnou rezervaci jiného kupce zruší)
   * a zapíše systémovou zprávu. Inzerát zůstává aktivní, jen je rezervovaný.
   */
  @Transactional
  public ConversationDetailResponse acceptOffer(Long conversationId, Long messageId) {
    User me = current.require();
    Conversation c = conversations.findById(conversationId)
        .orElseThrow(() -> ApiException.notFound("CONVERSATION_NOT_FOUND", "Konverzace nenalezena."));
    requireParticipant(c, me);
    if (!c.getSellerId().equals(me.getId()))
      throw ApiException.forbidden("ONLY_SELLER", "Nabídku může přijmout jen prodejce.");
    if (c.getHiddenAt() != null)
      throw ApiException.conflict("CONVERSATION_HIDDEN", "Konverzace byla moderátorem odstraněna.");
    ChatMessage offer = requirePendingOffer(c, messageId);

    Listing listing = listings.findByIdForUpdate(c.getListingId())
        .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!"active".equals(listing.getStatus()))
      throw ApiException.conflict("LISTING_NOT_ACTIVE", "Inzerát už není aktivní.");
    if (!listing.getSellerId().equals(me.getId()))
      throw ApiException.forbidden("NOT_OWNER", "Nejste vlastníkem inzerátu.");

    BigDecimal offered = PriceRules.normalize(offer.getOfferPriceCzk());
    listingService.updatePriceForAcceptedOffer(listing, me, offered);
    ReservationService.AssignmentResult res =
        reservationService.reserveForBuyer(listing, c.getBuyerId(), offered, me.getId());

    offer.setOfferStatus(ChatMessage.OFFER_ACCEPTED);
    offer.setOfferAcceptedAt(OffsetDateTime.now());
    messages.save(offer);
    // Ostatní nevyřízené nabídky v této konverzaci už nemá smysl přijímat.
    for (ChatMessage other : messages.findByConversationIdOrderByIdAsc(c.getId())) {
      if (other.getId().equals(offer.getId())) continue;
      if (ChatMessage.KIND_OFFER.equals(other.getKind())
          && ChatMessage.OFFER_PENDING.equals(other.getOfferStatus())) {
        other.setOfferStatus(ChatMessage.OFFER_REJECTED);
        messages.save(other);
      }
    }
    notifyCancelledReservations(c, res.cancelled());
    String buyerName = users.findById(c.getBuyerId()).map(User::getDisplayName).orElse(null);
    appendSystemMessage(c, me.getId(),
        "Přijata nabídka " + PriceRules.display(offered) + ". Cena inzerátu změněna na "
            + PriceRules.display(offered) + " a inzerát je rezervován pro kupujícího"
            + (buyerName == null ? "" : " " + buyerName) + ".");
    // Místo obchodu se vrátí souhrn nově přiřazené rezervace (stejné místo v JSON).
    return conversationDetail(conversationId)
        .withOfferResult(offer.getId(), null, reservationService.summary(res.reservation()));
  }

  /** Prodejce ručně rezervuje inzerát vybranému zájemci z chatu (bez nabídky ceny). */
  @Transactional
  public ConversationDetailResponse reserveForBuyer(Long conversationId) {
    User me = current.require();
    Conversation c = conversations.findById(conversationId)
        .orElseThrow(() -> ApiException.notFound("CONVERSATION_NOT_FOUND", "Konverzace nenalezena."));
    requireParticipant(c, me);
    if (!c.getSellerId().equals(me.getId()))
      throw ApiException.forbidden("ONLY_SELLER", "Rezervovat kupujícímu může jen prodejce.");
    if (c.getHiddenAt() != null)
      throw ApiException.conflict("CONVERSATION_HIDDEN", "Konverzace byla moderátorem odstraněna.");
    Listing listing = listings.findByIdForUpdate(c.getListingId())
        .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!"active".equals(listing.getStatus()))
      throw ApiException.conflict("LISTING_NOT_ACTIVE", "Inzerát už není aktivní.");
    ReservationService.AssignmentResult res =
        reservationService.reserveForBuyer(listing, c.getBuyerId(), listing.getPriceCzk(), me.getId());
    notifyCancelledReservations(c, res.cancelled());
    String buyerName = users.findById(c.getBuyerId()).map(User::getDisplayName).orElse(null);
    appendSystemMessage(c, me.getId(),
        "Prodejce rezervoval inzerát za " + PriceRules.display(listing.getPriceCzk())
            + " kupujícímu" + (buyerName == null ? "" : " " + buyerName)
            + ". Inzerát zůstává v nabídce jako rezervovaný.");
    return conversationDetail(conversationId)
        .withOfferResult(null, null, reservationService.summary(res.reservation()));
  }

  private void notifyCancelledReservations(Conversation currentConv, List<Reservation> cancelled) {
    for (Reservation other : cancelled) {
      Conversation otherConv = conversations
          .findByBuyerIdAndSellerIdAndListingId(other.getBuyerId(), other.getSellerId(), other.getListingId())
          .orElse(null);
      if (otherConv == null || otherConv.getHiddenAt() != null || otherConv.getId().equals(currentConv.getId())) {
        continue;
      }
      appendSystemMessage(otherConv, other.getSellerId(),
          "Rezervace byla zrušena — prodejce vybral jiného kupujícího.");
    }
  }

  private void appendSystemMessage(Conversation c, Long senderId, String body) {
    ChatMessage m = new ChatMessage();
    m.setConversationId(c.getId());
    m.setSenderId(senderId);
    m.setBodyText(body);
    m.setSentAt(OffsetDateTime.now());
    m.setKind(ChatMessage.KIND_SYSTEM);
    ChatMessage saved = messages.save(m);
    List<Long> participants = participants(c);
    realtime.sendToUsersAfterCommit(participants, "chat_message",
        Map.of("message", messageResponse(saved)));
    realtime.sendToUsersAfterCommit(participants, "conversation_changed",
        Map.of("conversationId", c.getId()));
  }

  private static List<Long> participants(Conversation c) {
    return List.of(c.getBuyerId(), c.getSellerId());
  }

  private static void requireParticipant(Conversation c, User me) {
    if (!c.getBuyerId().equals(me.getId()) && !c.getSellerId().equals(me.getId()))
      throw ApiException.forbidden("NOT_PARTICIPANT", "Nejste účastníkem konverzace.");
  }

  public List<ConversationResponse> myConversations() {
    User me = current.require();
    return conversations.findByBuyerIdOrSellerIdOrderByIdDesc(me.getId(), me.getId()).stream()
        .filter(c -> c.getHiddenAt() == null)
        .map(c -> new ConversationResponse(c.getId(), c.getListingId(), c.getBuyerId(),
            c.getSellerId(), c.getCreatedAt()))
        .toList();
  }

  /**
   * Souhrn konverzací pro polling klienta: poslední zpráva + název protistrany
   * a inzerátu jedním dávkovým dotazem (klient nemusí sahat pro každou konverzaci
   * zvlášť pro zprávy, profil i inzerát). Skryté konverzace se neuvádějí.
   */
  @Transactional(readOnly = true)
  public List<ConversationPollResponse> myConversationSummaries() {
    User me = current.require();
    var convs = conversations.findByBuyerIdOrSellerIdOrderByIdDesc(me.getId(), me.getId()).stream()
        .filter(c -> c.getHiddenAt() == null).toList();
    if (convs.isEmpty()) return List.of();
    var latestByConv = new HashMap<Long, ChatMessage>();
    for (ChatMessage m : messages.findByConversationIdInOrderByConversationIdAscIdDesc(
        convs.stream().map(Conversation::getId).toList())) {
      latestByConv.putIfAbsent(m.getConversationId(), m);
    }
    var titles = new HashMap<Long, String>();
    listings.findAllById(convs.stream().map(Conversation::getListingId).distinct().toList())
        .forEach(l -> titles.put(l.getId(), l.getTitle()));
    var names = new HashMap<Long, String>();
    users.findAllById(convs.stream()
            .map(c -> me.getId().equals(c.getBuyerId()) ? c.getSellerId() : c.getBuyerId())
            .distinct().toList())
        .forEach(u -> names.put(u.getId(), u.getDisplayName()));
    return convs.stream().map(c -> {
      long otherId = me.getId().equals(c.getBuyerId()) ? c.getSellerId() : c.getBuyerId();
      ChatMessage last = latestByConv.get(c.getId());
      // Lehčí tvar poslední zprávy (bez conversationId/offerAcceptedAt) jako dřív.
      LastMessageResponse lastMessage = last == null ? null : new LastMessageResponse(
          last.getId(), last.getSenderId(), last.getBodyText(), last.getSentAt(),
          last.getKind() == null ? ChatMessage.KIND_USER : last.getKind(),
          last.getOfferPriceCzk() == null ? null : last.getOfferPriceCzk().setScale(PriceRules.SCALE),
          last.getOfferStatus());
      return new ConversationPollResponse(c.getId(), c.getListingId(), titles.get(c.getListingId()),
          c.getBuyerId(), c.getSellerId(), otherId, names.get(otherId), lastMessage);
    }).toList();
  }

  /** Počet zájemců o inzerát = distinct kupující s konverzací (sociální důkaz, veřejné). */
  @Transactional(readOnly = true)
  public InterestResponse interest(Long listingId) {
    listings.findById(listingId)
        .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    long distinctBuyers = conversations.findByListingId(listingId).stream()
        .map(Conversation::getBuyerId).distinct().count();
    return new InterestResponse(listingId, distinctBuyers);
  }
}
