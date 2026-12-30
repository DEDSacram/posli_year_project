package cz.bazar.service;

import cz.bazar.domain.*;
import cz.bazar.dto.Dtos.ReviewCreate;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.*;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.RateLimitProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * Závody check-then-insert: porušení unikátního indexu v REQUIRES_NEW transakci
 * se překládá na sémantickou odpověď, ne na obecný 409 CONFLICT z rollbacku.
 */
class IntegrityRaceTest {

  private IntegrityTxOps txOps;
  private CurrentUserService current;
  private User me;

  @BeforeEach
  void setUp() {
    txOps = mock(IntegrityTxOps.class);
    current = mock(CurrentUserService.class);
    me = new User();
    me.setId(1L);
    me.setEmail("ja@t.cz");
    when(current.require()).thenReturn(me);
  }

  @Test
  void favoriteRaceIsIdempotentSuccess() {
    var favorites = mock(FavoriteRepository.class);
    var listings = mock(ListingRepository.class);
    var service = new FavoriteService(favorites, listings, mock(ListingService.class), current, txOps);
    Listing l = new Listing();
    l.setId(7L);
    l.setSellerId(2L);
    l.setStatus("active");
    l.setPriceCzk(new BigDecimal("500.00"));
    when(listings.findById(7L)).thenReturn(Optional.of(l));
    when(favorites.existsByUserIdAndListingId(1L, 7L)).thenReturn(false);
    when(txOps.insertFavorite(any())).thenThrow(new DataIntegrityViolationException("dup"));

    var out = service.add(7L);

    assertThat(out).containsEntry("favorited", true);
  }

  @Test
  void reviewRaceBecomesReviewExists409() {
    var reviews = mock(ReviewRepository.class);
    var transactions = mock(SaleTransactionRepository.class);
    var service = new ReviewService(reviews, transactions, current, mock(DisputeService.class), txOps);
    SaleTransaction t = new SaleTransaction();
    t.setId(50L);
    t.setBuyerId(1L);
    t.setSellerId(2L);
    t.setListingId(7L);
    t.setStatus("completed");
    when(transactions.findById(50L)).thenReturn(Optional.of(t));
    when(reviews.existsByTransactionIdAndReviewerId(50L, 1L)).thenReturn(false);
    when(txOps.insertReview(any())).thenThrow(new DataIntegrityViolationException("dup"));

    assertThatThrownBy(() -> service.create(50L, new ReviewCreate((short) 5, "super")))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("REVIEW_EXISTS"));
  }

  @Test
  void conversationRaceReturnsExistingConversation() {
    var conversations = mock(ConversationRepository.class);
    var listings = mock(ListingRepository.class);
    var service = new ChatService(conversations, mock(ChatMessageRepository.class), listings,
        current, mock(ApiRateLimiter.class), new RateLimitProperties(), txOps, mock(UserRepository.class),
        mock(ListingService.class), mock(ReservationService.class), mock(SaleTransactionRepository.class),
        mock(ReservationRepository.class), mock(RealtimeService.class));
    Listing l = new Listing();
    l.setId(7L);
    l.setSellerId(2L);
    l.setStatus("active");
    when(listings.findById(7L)).thenReturn(Optional.of(l));
    Conversation existing = new Conversation();
    existing.setId(9L);
    existing.setBuyerId(1L);
    existing.setSellerId(2L);
    existing.setListingId(7L);
    when(conversations.findByBuyerIdAndSellerIdAndListingId(1L, 2L, 7L))
        .thenReturn(Optional.empty()).thenReturn(Optional.of(existing));
    when(txOps.insertConversation(any())).thenThrow(new DataIntegrityViolationException("dup"));

    assertThat(service.getOrCreate(7L)).isSameAs(existing);
  }
}
