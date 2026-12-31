package cz.bazar.service;

import cz.bazar.domain.ChatMessage;
import cz.bazar.domain.Conversation;
import cz.bazar.domain.Listing;
import cz.bazar.domain.Review;
import cz.bazar.domain.SaleTransaction;
import cz.bazar.domain.User;
import cz.bazar.dto.TransactionDtos.BuyerOverviewSide;
import cz.bazar.dto.TransactionDtos.DealOverviewResponse;
import cz.bazar.dto.TransactionDtos.SellerOverviewSide;
import cz.bazar.dto.TransactionDtos.TransactionResponse;
import cz.bazar.dto.TransactionDtos.WithdrawalRightsResponse;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class TransactionService {
  /** Právo spotřebitele na odstoupení od smlouvy: 14 dní od uzavření (§ 1829 OZ). */
  public static final int WITHDRAWAL_DAYS = 14;

  private final SaleTransactionRepository transactions;
  private final ReservationRepository reservations;
  private final ListingRepository listings;
  private final ReviewRepository reviewRepo;
  private final UserRepository users;
  private final ConversationRepository conversations;
  private final ChatMessageRepository messages;
  private final CurrentUserService current;
  private final AuditService audit;
  private final RealtimeService realtime;
  private final Dac7ArchiveService dac7Archive;

  /**
   * Odstoupení spotřebitele od smlouvy (§ 1829 OZ). Smí ho učinit jen kupující,
   * jen u obchodníka a jen do 14 dní od dokončení obchodu.
   */
  @Transactional
  public SaleTransaction withdraw(Long id, String reason) {
    User me = current.require();
    SaleTransaction t = require(id);
    if (!t.getBuyerId().equals(me.getId()))
      throw ApiException.forbidden("ONLY_BUYER", "Odstoupit může jen kupující.");
    if (!"completed".equals(t.getStatus()))
      throw ApiException.badRequest("INVALID_STATUS", "Odstoupení je možné jen u dokončeného obchodu.");
    if (!"trader".equals(t.getSellerTypeSnapshot()))
      throw ApiException.badRequest("WITHDRAWAL_NOT_APPLIES", "Právo odstoupení se vztahuje jen na nákupy od obchodníka.");
    if (t.getCompletedAt() == null)
      throw ApiException.badRequest("WITHDRAWAL_NOT_APPLIES", "U obchodu chybí datum dokončení.");
    OffsetDateTime deadline = t.getCompletedAt().plusDays(WITHDRAWAL_DAYS);
    if (OffsetDateTime.now().isAfter(deadline))
      throw ApiException.badRequest("WITHDRAWAL_EXPIRED",
          "Lhůta 14 dní pro odstoupení už uplynula.");
    t.setStatus("withdrawn");
    t.setWithdrawnAt(OffsetDateTime.now());
    t.setWithdrawalReason(reason);
    SaleTransaction saved = transactions.save(t);
    dac7Archive.updateSaleStatus(saved);
    // Odstoupení znamená, že k prodeji nedošlo: inzerát se vrátí do nabídky,
    // pokud kvůli němu neběží jiné dokončené obchody.
    if (!transactions.existsByListingIdAndStatus(t.getListingId(), "completed")) {
      listings.findById(t.getListingId()).ifPresent(listing -> {
        if ("completed".equals(listing.getStatus())) {
          listing.setStatus("active");
          listings.save(listing);
        }
      });
    }
    audit.log(me.getId(), "TRANSACTION_WITHDRAWN", "transaction", id);
    appendSystemMessage(t, me.getId(), "Odstoupení od smlouvy — obchod byl zrušen a inzerát vrácen do nabídky.");
    return saved;
  }

  /** Systémová zpráva do chatu konverzace k danému inzerátu a kupci (pokud existuje). */
  private void appendSystemMessage(SaleTransaction t, Long senderId, String body) {
    Conversation c = conversations
        .findByBuyerIdAndSellerIdAndListingId(t.getBuyerId(), t.getSellerId(), t.getListingId())
        .orElse(null);
    if (c == null || c.getHiddenAt() != null) return;
    ChatMessage m = new ChatMessage();
    m.setConversationId(c.getId());
    m.setSenderId(senderId);
    m.setBodyText(body);
    m.setSentAt(OffsetDateTime.now());
    m.setKind(ChatMessage.KIND_SYSTEM);
    ChatMessage saved = messages.save(m);
    List<Long> participants = List.of(c.getBuyerId(), c.getSellerId());
    realtime.sendToUsersAfterCommit(participants, "chat_message",
        Map.of("message", ChatService.messageResponse(saved)));
    realtime.sendToUsersAfterCommit(participants, "conversation_changed",
        Map.of("conversationId", c.getId()));
  }

  /**
   * Právo odstoupení pro danou transakci — používá UI k zobrazení tlačítka i data konce lhůty.
   */
  @Transactional(readOnly = true)
  public WithdrawalRightsResponse withdrawalRights(Long id) {
    User me = current.require();
    SaleTransaction t = require(id);
    requireParticipant(t, me);
    OffsetDateTime deadline = t.getCompletedAt() == null ? null : t.getCompletedAt().plusDays(WITHDRAWAL_DAYS);
    return new WithdrawalRightsResponse(
        "trader".equals(t.getSellerTypeSnapshot()),
        WITHDRAWAL_DAYS,
        t.getCompletedAt(),
        deadline,
        "completed".equals(t.getStatus()) && deadline != null
            && !OffsetDateTime.now().isAfter(deadline) && "trader".equals(t.getSellerTypeSnapshot()),
        "trader".equals(t.getSellerTypeSnapshot())
            ? "Nákup od obchodníka — máte " + WITHDRAWAL_DAYS + " dní na odstoupení od smlouvy dle § 1829 OZ."
            : "Nákup od soukromé osoby — právo odstoupení se neuplatní.");
  }

  public TransactionResponse toResponse(SaleTransaction t) {
    Long me = current.currentUserId();
    boolean hasReview = reviewRepo.existsByTransactionId(t.getId());
    boolean hasMyReview = me != null && reviewRepo.existsByTransactionIdAndReviewerId(t.getId(), me);
    return toResponseInternal(t, listings.findById(t.getListingId()).map(Listing::getTitle).orElse(null),
        hasReview, hasMyReview);
  }

  public TransactionResponse toResponseInternal(SaleTransaction t, String listingTitle,
                                                 boolean hasReview, boolean hasMyReview) {
    return new TransactionResponse(
        t.getId(), t.getListingId(), listingTitle, t.getBuyerId(), t.getSellerId(),
        t.getPriceCzk() == null ? null : t.getPriceCzk().setScale(PriceRules.SCALE),
        t.getStatus(), t.getSellerTypeSnapshot(), t.getCompletedAt(), t.getWithdrawnAt(),
        t.getConfirmedAt() != null, t.getConfirmedAt(), roleOf(t), hasReview, hasMyReview);
  }

  /**
   * Historie obchodů přihlášeného — kupce i prodejce, s volitelným omezením na roli
   * (`?role=buyer|seller`), nejnovější první. Obsahuje jen completed/withdrawn.
   */
  @Transactional(readOnly = true)
  public List<TransactionResponse> mine(String role) {
    User me = current.require();
    String r = role == null ? "all" : role.toLowerCase();
    if (!Set.of("all", "buyer", "seller").contains(r))
      throw ApiException.badRequest("INVALID_ROLE", "Role musí být buyer, seller nebo all.");
    List<SaleTransaction> all = switch (r) {
      case "buyer" -> transactions.findByBuyerIdOrderByIdDesc(me.getId());
      case "seller" -> transactions.findBySellerIdOrderByIdDesc(me.getId());
      default -> transactions.findByBuyerIdOrSellerIdOrderByIdDesc(me.getId(), me.getId());
    };
    // Dávkově: názvy inzerátů + příznak vlastní recenze jedním dotazem každý (proti N+1).
    var titles = new HashMap<Long, String>();
    listings.findAllById(all.stream().map(SaleTransaction::getListingId).distinct().toList())
        .forEach(l -> titles.put(l.getId(), l.getTitle()));
    var reviewedTx = new HashSet<Long>();
    var myReviewedTx = new HashSet<Long>();
    if (!all.isEmpty()) {
      for (Review rv : reviewRepo.findByTransactionIdIn(
          all.stream().map(SaleTransaction::getId).toList())) {
        reviewedTx.add(rv.getTransactionId());
        if (me.getId().equals(rv.getReviewerId())) myReviewedTx.add(rv.getTransactionId());
      }
    }
    return all.stream()
        .map(t -> toResponseInternal(t, titles.get(t.getListingId()),
            reviewedTx.contains(t.getId()), myReviewedTx.contains(t.getId())))
        .toList();
  }

  /**
   * Přehled obchodů — souhrn prodejů a nákupů včetně získaného hodnocení
   * (zadání: „Přehled obchodů prodejce“).
   */
  @Transactional(readOnly = true)
  public DealOverviewResponse overview() {
    User me = current.require();
    Long id = me.getId();
    return new DealOverviewResponse(sellerSide(id), buyerSide(id));
  }

  /** Společná část obou stran: počty obchodů podle stavu + průměrné hodnocení. */
  private record SideCounts(long reserved, long completed, long withdrawn,
                            double ratingAverage, long ratingCount) {}

  private SideCounts sideCounts(Long userId, boolean seller) {
    var rows = seller ? transactions.countByStatusForSeller(userId) : transactions.countByStatusForBuyer(userId);
    long completed = 0, withdrawn = 0;
    for (Object[] r : rows) {
      String status = String.valueOf(r[0]);
      long n = r[1] instanceof Long v ? v : 0;
      switch (status) {
        case "completed" -> completed = n;
        case "withdrawn" -> withdrawn = n;
        default -> { /* neznámý stav přeskočit */ }
      }
    }
    long reserved = seller
        ? reservations.countBySellerIdAndStatusIn(userId, ReservationService.ACTIVE)
        : reservations.countByBuyerIdAndStatusIn(userId, ReservationService.ACTIVE);
    var stats = reviewRepo.ratingStats(userId, seller ? Review.ROLE_SELLER : Review.ROLE_BUYER);
    Object[] s = stats.isEmpty() ? null : stats.get(0);
    double avg = s != null && s[0] instanceof Number n ? n.doubleValue() : 0;
    long count = s != null && s[1] instanceof Number n ? n.longValue() : 0;
    double ratingAverage = Math.round(avg * 10.0) / 10.0;
    return new SideCounts(reserved, completed, withdrawn, ratingAverage, count);
  }

  private SellerOverviewSide sellerSide(Long userId) {
    SideCounts c = sideCounts(userId, true);
    // Tržby vidí jen strana prodávajícího (kupující je nemá).
    return new SellerOverviewSide(c.reserved(), c.completed(), c.withdrawn(),
        transactions.sumCompletedBySeller(userId), c.ratingAverage(), c.ratingCount());
  }

  private BuyerOverviewSide buyerSide(Long userId) {
    SideCounts c = sideCounts(userId, false);
    return new BuyerOverviewSide(c.reserved(), c.completed(), c.withdrawn(),
        c.ratingAverage(), c.ratingCount());
  }

  private SaleTransaction require(Long id) {
    return transactions.findById(id)
        .orElseThrow(() -> ApiException.notFound("TRANSACTION_NOT_FOUND", "Transakce nenalezena."));
  }

  private void requireParticipant(SaleTransaction t, User me) {
    if (!t.getBuyerId().equals(me.getId()) && !t.getSellerId().equals(me.getId()))
      throw ApiException.forbidden("NOT_PARTICIPANT", "Nejste účastníkem transakce.");
  }

  /** "buyer" | "seller" z pohledu přihlášeného; null, pokud není přihlášen ani účastník. */
  private String roleOf(SaleTransaction t) {
    Long me = current.currentUserId();
    if (me == null) return null;
    if (me.equals(t.getBuyerId())) return "buyer";
    if (me.equals(t.getSellerId())) return "seller";
    return null;
  }
}
