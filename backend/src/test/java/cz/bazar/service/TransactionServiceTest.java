package cz.bazar.service;

import cz.bazar.domain.Listing;
import cz.bazar.domain.SaleTransaction;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.ChatMessageRepository;
import cz.bazar.repository.ConversationRepository;
import cz.bazar.repository.ListingRepository;
import cz.bazar.repository.ReservationRepository;
import cz.bazar.repository.ReviewRepository;
import cz.bazar.repository.SaleTransactionRepository;
import cz.bazar.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Dokončené obchody, odstoupení spotřebitele (14 dní, § 1829 OZ) a přehled obchodů. */
class TransactionServiceTest {

  private SaleTransactionRepository transactions;
  private ReservationRepository reservations;
  private ListingRepository listings;
  private ReviewRepository reviews;
  private UserRepository users;
  private CurrentUserService current;
  private TransactionService service;

  @BeforeEach
  void setUp() {
    transactions = mock(SaleTransactionRepository.class);
    reservations = mock(ReservationRepository.class);
    listings = mock(ListingRepository.class);
    reviews = mock(ReviewRepository.class);
    users = mock(UserRepository.class);
    current = mock(CurrentUserService.class);
    service = new TransactionService(transactions, reservations, listings, reviews, users,
        mock(ConversationRepository.class), mock(ChatMessageRepository.class),
        current, mock(AuditService.class), mock(RealtimeService.class), mock(Dac7ArchiveService.class));
    when(current.currentUserId()).thenReturn(1L);
    when(users.findById(anyLong())).thenReturn(Optional.empty());
    when(transactions.save(any(SaleTransaction.class))).thenAnswer(inv -> inv.getArgument(0));
  }

  private static User user(Long id) {
    User u = new User();
    u.setId(id);
    u.setDisplayName("U" + id);
    u.setSellerType("private");
    return u;
  }

  private SaleTransaction tx(String status, String sellerType, OffsetDateTime completedAt) {
    SaleTransaction t = new SaleTransaction();
    t.setId(50L);
    t.setListingId(7L);
    t.setBuyerId(1L);
    t.setSellerId(2L);
    t.setPriceCzk(new BigDecimal("1500.00"));
    t.setStatus(status);
    t.setSellerTypeSnapshot(sellerType);
    t.setCompletedAt(completedAt);
    return t;
  }

  // ---------- odstoupení od smlouvy ----------

  @Test
  void buyerCanWithdrawWithin14DaysFromTrader() {
    when(current.require()).thenReturn(user(1L));
    SaleTransaction t = tx("completed", "trader", OffsetDateTime.now().minusDays(3));
    when(transactions.findById(50L)).thenReturn(Optional.of(t));

    var out = service.toResponse(service.withdraw(50L, "vadný výrobek"));

    assertThat(out.status()).isEqualTo("withdrawn");
    assertThat(out.withdrawnAt()).isNotNull();
    assertThat(t.getWithdrawalReason()).isEqualTo("vadný výrobek");
  }

  @Test
  void withdrawalAfter14DaysIsRejected() {
    when(current.require()).thenReturn(user(1L));
    SaleTransaction t = tx("completed", "trader", OffsetDateTime.now().minusDays(15));
    when(transactions.findById(50L)).thenReturn(Optional.of(t));

    assertThatThrownBy(() -> service.withdraw(50L, null))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("WITHDRAWAL_EXPIRED"));
    assertThat(t.getStatus()).isEqualTo("completed");
  }

  @Test
  void withdrawalExactlyOnDay14IsStillAllowed() {
    when(current.require()).thenReturn(user(1L));
    SaleTransaction t = tx("completed", "trader", OffsetDateTime.now().minusDays(14).plusMinutes(5));
    when(transactions.findById(50L)).thenReturn(Optional.of(t));

    assertThat(service.toResponse(service.withdraw(50L, null)).status()).isEqualTo("withdrawn");
  }

  @Test
  void privateSellerSaleHasNoWithdrawalRight() {
    when(current.require()).thenReturn(user(1L));
    SaleTransaction t = tx("completed", "private", OffsetDateTime.now().minusDays(1));
    when(transactions.findById(50L)).thenReturn(Optional.of(t));

    assertThatThrownBy(() -> service.withdraw(50L, null))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("WITHDRAWAL_NOT_APPLIES"));
  }

  @Test
  void sellerCannotWithdrawOnBehalfOfBuyer() {
    when(current.require()).thenReturn(user(2L));
    SaleTransaction t = tx("completed", "trader", OffsetDateTime.now().minusDays(1));
    when(transactions.findById(50L)).thenReturn(Optional.of(t));

    assertThatThrownBy(() -> service.withdraw(50L, null))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("ONLY_BUYER"));
  }

  @Test
  void cannotWithdrawNotCompletedTransaction() {
    when(current.require()).thenReturn(user(1L));
    SaleTransaction t = tx("withdrawn", "trader", null);
    when(transactions.findById(50L)).thenReturn(Optional.of(t));

    assertThatThrownBy(() -> service.withdraw(50L, null))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("INVALID_STATUS"));
  }

  @Test
  void withdrawalRightsReportDeadlineAndEligibility() {
    when(current.require()).thenReturn(user(1L));
    SaleTransaction t = tx("completed", "trader", OffsetDateTime.now().minusDays(2));
    when(transactions.findById(50L)).thenReturn(Optional.of(t));

    var rights = service.withdrawalRights(50L);

    assertThat(rights.applies()).isTrue();
    assertThat(rights.eligible()).isTrue();
    assertThat(rights.days()).isEqualTo(14);
    assertThat(rights.deadline()).isAfter(OffsetDateTime.now());
  }

  @Test
  void withdrawalRightsAreFalseForPrivateSeller() {
    when(current.require()).thenReturn(user(1L));
    when(transactions.findById(50L)).thenReturn(Optional.of(tx("completed", "private", OffsetDateTime.now())));

    var rights = service.withdrawalRights(50L);

    assertThat(rights.applies()).isFalse();
    assertThat(rights.eligible()).isFalse();
    assertThat(rights.explanationCs()).contains("soukrom");
  }

  @Test
  void outsiderCannotSeeWithdrawalRights() {
    when(current.require()).thenReturn(user(99L));
    when(transactions.findById(50L)).thenReturn(Optional.of(tx("completed", "trader", OffsetDateTime.now())));

    assertThatThrownBy(() -> service.withdrawalRights(50L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("NOT_PARTICIPANT"));
  }

  // ---------- přehled obchodů ----------

  @Test
  void overviewAggregatesSellerSide() {
    when(current.require()).thenReturn(user(1L));
    when(transactions.countByStatusForSeller(1L)).thenReturn(List.<Object[]>of(
        new Object[]{"completed", 4L}, new Object[]{"withdrawn", 1L}));
    when(reservations.countBySellerIdAndStatusIn(eq(1L), anyCollection())).thenReturn(2L);
    when(reservations.countByBuyerIdAndStatusIn(eq(1L), anyCollection())).thenReturn(0L);
    when(transactions.sumCompletedBySeller(1L)).thenReturn(new BigDecimal("9800.00"));
    Object[] stats = {4.75d, 8L};
    when(reviews.ratingStats(1L, "seller"))
        .thenReturn(new ArrayList<Object[]>(Collections.singletonList(stats)));
    when(reviews.ratingStats(1L, "buyer")).thenReturn(new ArrayList<>());

    var out = service.overview();
    var seller = out.asSeller();

    assertThat(seller.completed()).isEqualTo(4L);
    assertThat(seller.reserved()).isEqualTo(2L);
    assertThat(seller.withdrawn()).isEqualTo(1L);
    assertThat(seller.revenueCzk()).isEqualTo(new BigDecimal("9800.00"));
    assertThat(seller.ratingAverage()).isEqualTo(4.8);
    assertThat(seller.ratingCount()).isEqualTo(8L);
  }

  @Test
  void overviewBuyerSideIncludesBuyerRatingButNoRevenue() {
    when(current.require()).thenReturn(user(1L));
    when(transactions.countByStatusForBuyer(1L))
        .thenReturn(java.util.Collections.singletonList(new Object[]{"completed", 1L}));
    when(transactions.countByStatusForSeller(1L)).thenReturn(List.<Object[]>of());
    when(reservations.countByBuyerIdAndStatusIn(eq(1L), anyCollection())).thenReturn(0L);
    when(reservations.countBySellerIdAndStatusIn(eq(1L), anyCollection())).thenReturn(0L);
    when(transactions.sumCompletedBySeller(1L)).thenReturn(BigDecimal.ZERO);
    when(reviews.ratingStats(1L, "seller")).thenReturn(new java.util.ArrayList<>());
    when(reviews.ratingStats(1L, "buyer")).thenReturn(new java.util.ArrayList<>(
        Collections.singletonList(new Object[]{5.0d, 2L})));

    var out = service.overview();
    var buyer = out.asBuyer();

    assertThat(buyer.completed()).isEqualTo(1L);
    assertThat(buyer.reserved()).isZero();
    assertThat(buyer.ratingAverage()).isEqualTo(5.0);
    assertThat(buyer.ratingCount()).isEqualTo(2L);
    // Strana kupujícího má vlastní typ bez tržeb — „revenueCzk“ sem nemůže uniknout.
  }

  @Test
  void mineRejectsUnknownRole() {
    when(current.require()).thenReturn(user(1L));
    assertThatThrownBy(() -> service.mine("admin"))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("INVALID_ROLE"));
  }

  @Test
  void mineFiltersBySellerRole() {
    when(current.require()).thenReturn(user(1L));
    SaleTransaction asSeller = tx("completed", "private", OffsetDateTime.now());
    asSeller.setSellerId(1L);  // prodejcem jsem já
    asSeller.setBuyerId(9L);   // kupcem nejsem
    when(transactions.findBySellerIdOrderByIdDesc(1L)).thenReturn(List.of(asSeller));
    when(listings.findById(7L)).thenReturn(Optional.empty());
    when(reviews.existsByTransactionIdAndReviewerId(anyLong(), anyLong())).thenReturn(false);
    when(reviews.existsByTransactionId(anyLong())).thenReturn(false);
    when(reviews.findByTransactionIdIn(anyList())).thenReturn(List.of());

    var rows = service.mine("SELLER"); // velikost písmen není důležitá

    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).role()).isEqualTo("seller");
    verify(transactions).findBySellerIdOrderByIdDesc(1L);
  }

  @Test
  void roleOfReportsBuyerForLoggedInBuyer() {
    when(current.require()).thenReturn(user(1L));
    when(transactions.findByBuyerIdOrderByIdDesc(1L)).thenReturn(List.of(tx("completed", "private", OffsetDateTime.now())));
    when(listings.findById(7L)).thenReturn(Optional.empty());
    when(reviews.existsByTransactionIdAndReviewerId(anyLong(), anyLong())).thenReturn(false);
    when(reviews.existsByTransactionId(anyLong())).thenReturn(false);
    when(reviews.findByTransactionIdIn(anyList())).thenReturn(List.of());

    assertThat(service.mine("buyer").get(0).role()).isEqualTo("buyer");
  }

  @Test
  void toResponseIncludesReviewFlag() {
    when(listings.findById(7L)).thenReturn(Optional.empty());
    when(reviews.existsByTransactionId(50L)).thenReturn(true);
    when(reviews.existsByTransactionIdAndReviewerId(50L, 1L)).thenReturn(true);

    var m = service.toResponse(tx("completed", "private", OffsetDateTime.now()));

    assertThat(m.hasReview()).isTrue();
    assertThat(m.hasMyReview()).isTrue();
    assertThat(m.priceCzk()).isEqualTo(new BigDecimal("1500.00"));
  }

  @Test
  void withdrawRestoresListingToActiveWhenNoOtherCompletedSale() {
    when(current.require()).thenReturn(user(1L));
    SaleTransaction t = tx("completed", "trader", OffsetDateTime.now().minusDays(2));
    when(transactions.findById(50L)).thenReturn(Optional.of(t));
    Listing l = new Listing();
    l.setId(7L);
    l.setStatus("completed");
    when(listings.findById(7L)).thenReturn(Optional.of(l));
    when(transactions.existsByListingIdAndStatus(7L, "completed")).thenReturn(false);

    service.withdraw(50L, null);

    assertThat(l.getStatus()).isEqualTo("active");
  }

  @Test
  void guestSeesTransactionWithNullRole() {
    when(current.currentUserId()).thenReturn(null);
    when(listings.findById(7L)).thenReturn(Optional.empty());
    when(reviews.existsByTransactionIdAndReviewerId(anyLong(), anyLong())).thenReturn(false);
    when(reviews.existsByTransactionId(anyLong())).thenReturn(false);
    when(reviews.findByTransactionIdIn(anyList())).thenReturn(List.of());

    assertThat(service.toResponse(tx("completed", "private", OffsetDateTime.now())).role()).isNull();
  }
}
