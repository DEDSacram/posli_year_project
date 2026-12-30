package cz.bazar.service;

import cz.bazar.config.ReservationProperties;
import cz.bazar.domain.Listing;
import cz.bazar.domain.Reservation;
import cz.bazar.domain.SaleTransaction;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.ChatMessageRepository;
import cz.bazar.repository.ConversationRepository;
import cz.bazar.repository.ListingRepository;
import cz.bazar.repository.ReservationRepository;
import cz.bazar.repository.SaleTransactionRepository;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.RateLimitProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Rezervace oddělená od transakcí: pending → confirmed → completed (vznik transakce). */
class ReservationServiceTest {

  private ReservationRepository reservations;
  private ListingRepository listings;
  private SaleTransactionRepository transactions;
  private UserRepository users;
  private CurrentUserService current;
  private ReservationService service;

  @BeforeEach
  void setUp() {
    reservations = mock(ReservationRepository.class);
    listings = mock(ListingRepository.class);
    transactions = mock(SaleTransactionRepository.class);
    users = mock(UserRepository.class);
    current = mock(CurrentUserService.class);
    service = new ReservationService(reservations, listings, transactions, users,
        mock(ConversationRepository.class), mock(ChatMessageRepository.class), current,
        mock(ApiRateLimiter.class), new RateLimitProperties(), new ReservationProperties(),
        mock(AuditService.class), mock(Dac7ArchiveService.class), mock(RealtimeService.class));
    when(reservations.save(any(Reservation.class))).thenAnswer(inv -> inv.getArgument(0));
    when(transactions.save(any(SaleTransaction.class))).thenAnswer(inv -> inv.getArgument(0));
    when(users.findById(anyLong())).thenReturn(Optional.empty());
  }

  private static User user(Long id) {
    User u = new User();
    u.setId(id);
    u.setDisplayName("U" + id);
    u.setSellerType("private");
    return u;
  }

  private static Listing listing(long id, long sellerId, String price, String status) {
    Listing l = new Listing();
    l.setId(id);
    l.setSellerId(sellerId);
    l.setPriceCzk(new BigDecimal(price));
    l.setStatus(status);
    l.setSellerTypeSnapshot("private");
    l.setTitle("Věc");
    return l;
  }

  private static Reservation reservation(long id, long listingId, long buyerId, long sellerId,
                                         String status, String price) {
    Reservation r = new Reservation();
    r.setId(id);
    r.setListingId(listingId);
    r.setBuyerId(buyerId);
    r.setSellerId(sellerId);
    r.setPriceCzk(new BigDecimal(price));
    r.setStatus(status);
    r.setSellerTypeSnapshot("private");
    r.setCreatedAt(OffsetDateTime.now());
    return r;
  }

  @Test
  void reserveCreatesPendingWithPriceSnapshotAndTtl() {
    when(current.require()).thenReturn(user(1L));
    Listing l = listing(7L, 2L, "1500.00", "active");
    when(listings.findByIdForUpdate(7L)).thenReturn(Optional.of(l));
    when(reservations.findFirstByListingIdAndBuyerIdAndStatusInOrderByIdDesc(eq(7L), eq(1L), anyCollection()))
        .thenReturn(Optional.empty());
    when(reservations.existsByListingIdAndStatus(7L, Reservation.CONFIRMED)).thenReturn(false);

    var result = service.reserve(7L);

    assertThat(result.created()).isTrue();
    Reservation r = result.reservation();
    assertThat(r.getStatus()).isEqualTo(Reservation.PENDING);
    assertThat(r.getPriceCzk()).isEqualByComparingTo("1500");
    assertThat(r.getSellerTypeSnapshot()).isEqualTo("private");
    assertThat(r.getExpiresAt()).isAfter(OffsetDateTime.now().plusHours(47));
    verify(reservations).save(any(Reservation.class));
  }

  @Test
  void reservationIsIdempotentPerBuyerAndListing() {
    when(current.require()).thenReturn(user(1L));
    Listing l = listing(7L, 2L, "1500.00", "active");
    when(listings.findByIdForUpdate(7L)).thenReturn(Optional.of(l));
    Reservation existing = reservation(10L, 7L, 1L, 2L, Reservation.PENDING, "1500.00");
    when(reservations.findFirstByListingIdAndBuyerIdAndStatusInOrderByIdDesc(eq(7L), eq(1L), anyCollection()))
        .thenReturn(Optional.of(existing));

    var result = service.reserve(7L);

    assertThat(result.reservation()).isSameAs(existing);
    assertThat(result.created()).isFalse();
    verify(reservations, never()).save(any());
  }

  @Test
  void cannotReserveOwnListing() {
    when(current.require()).thenReturn(user(1L));
    when(listings.findByIdForUpdate(7L)).thenReturn(Optional.of(listing(7L, 1L, "100", "active")));

    assertThatThrownBy(() -> service.reserve(7L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("OWN_LISTING"));
  }

  @Test
  void confirmedReservationBlocksOtherBuyersButPendingDoesNot() {
    when(current.require()).thenReturn(user(1L));
    Listing l = listing(7L, 2L, "1500.00", "active");
    when(listings.findByIdForUpdate(7L)).thenReturn(Optional.of(l));
    when(reservations.findFirstByListingIdAndBuyerIdAndStatusInOrderByIdDesc(anyLong(), anyLong(), anyCollection()))
        .thenReturn(Optional.empty());
    when(reservations.existsByListingIdAndStatus(7L, Reservation.CONFIRMED)).thenReturn(true);

    assertThatThrownBy(() -> service.reserve(7L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("LISTING_RESERVED"));
    verify(reservations, never()).save(any());
  }

  @Test
  void confirmMovesPendingToConfirmedAndCancelsOtherPending() {
    Reservation mine = reservation(10L, 7L, 1L, 2L, Reservation.PENDING, "1500.00");
    Reservation other = reservation(11L, 7L, 3L, 2L, Reservation.PENDING, "1500.00");
    when(current.require()).thenReturn(user(2L));
    when(reservations.findById(10L)).thenReturn(Optional.of(mine));
    when(listings.findByIdForUpdate(7L)).thenReturn(Optional.of(listing(7L, 2L, "1500.00", "active")));
    when(reservations.findByListingIdAndStatusIn(eq(7L), anyCollection())).thenReturn(List.of(mine, other));

    Reservation saved = service.confirm(10L);

    assertThat(saved.getStatus()).isEqualTo(Reservation.CONFIRMED);
    assertThat(saved.getConfirmedAt()).isNotNull();
    assertThat(saved.getExpiresAt()).isAfter(OffsetDateTime.now().plusDays(6));
    assertThat(other.getStatus()).isEqualTo(Reservation.CANCELLED);
    assertThat(other.getClosedAt()).isNotNull();
  }

  @Test
  void confirmRequiresSeller() {
    Reservation mine = reservation(10L, 7L, 1L, 2L, Reservation.PENDING, "1500.00");
    when(current.require()).thenReturn(user(1L));
    when(reservations.findById(10L)).thenReturn(Optional.of(mine));

    assertThatThrownBy(() -> service.confirm(10L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("ONLY_SELLER"));
  }

  @Test
  void participantCanCancelActiveReservation() {
    Reservation r = reservation(10L, 7L, 1L, 2L, Reservation.CONFIRMED, "1500.00");
    when(current.require()).thenReturn(user(1L));
    when(reservations.findById(10L)).thenReturn(Optional.of(r));

    Reservation saved = service.cancel(10L);

    assertThat(saved.getStatus()).isEqualTo(Reservation.CANCELLED);
    assertThat(saved.getClosedAt()).isNotNull();
  }

  @Test
  void completeCreatesCompletedTransactionAndMarksListingSold() {
    Reservation r = reservation(10L, 7L, 1L, 2L, Reservation.CONFIRMED, "1500.00");
    r.setConfirmedAt(OffsetDateTime.now().minusHours(1));
    Listing l = listing(7L, 2L, "1500.00", "active");
    when(current.require()).thenReturn(user(1L));
    when(reservations.findById(10L)).thenReturn(Optional.of(r));
    when(listings.findByIdForUpdate(7L)).thenReturn(Optional.of(l));
    when(reservations.findByListingIdAndStatusIn(eq(7L), anyCollection())).thenReturn(List.of(r));

    SaleTransaction tx = service.complete(10L);

    assertThat(tx.getStatus()).isEqualTo("completed");
    assertThat(tx.getCompletedAt()).isNotNull();
    assertThat(tx.getPriceCzk()).isEqualByComparingTo("1500");
    assertThat(tx.getBuyerId()).isEqualTo(1L);
    assertThat(tx.getSellerId()).isEqualTo(2L);
    assertThat(r.getStatus()).isEqualTo(Reservation.COMPLETED);
    assertThat(l.getStatus()).isEqualTo("completed");
    verify(transactions).save(any(SaleTransaction.class));
  }

  @Test
  void completeRejectsPendingReservation() {
    Reservation r = reservation(10L, 7L, 1L, 2L, Reservation.PENDING, "1500.00");
    when(current.require()).thenReturn(user(1L));
    when(reservations.findById(10L)).thenReturn(Optional.of(r));

    assertThatThrownBy(() -> service.complete(10L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("INVALID_STATUS"));
    verify(transactions, never()).save(any());
  }

  @Test
  void expireOverdueMarksExpired() {
    Reservation pending = reservation(10L, 7L, 1L, 2L, Reservation.PENDING, "1500.00");
    Reservation confirmed = reservation(11L, 8L, 1L, 2L, Reservation.CONFIRMED, "1500.00");
    OffsetDateTime now = OffsetDateTime.now();
    when(reservations.findByStatusInAndExpiresAtBefore(anyCollection(), eq(now)))
        .thenReturn(List.of(pending, confirmed));

    int count = service.expireOverdue(now);

    assertThat(count).isEqualTo(2);
    assertThat(pending.getStatus()).isEqualTo(Reservation.EXPIRED);
    assertThat(confirmed.getStatus()).isEqualTo(Reservation.EXPIRED);
    assertThat(pending.getClosedAt()).isEqualTo(now);
    verify(reservations, times(2)).save(any(Reservation.class));
  }
}
