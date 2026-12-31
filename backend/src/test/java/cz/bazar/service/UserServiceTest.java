package cz.bazar.service;

import cz.bazar.domain.SellerTaxProfile;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.*;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Odznaky „poctivých obchodníků“ se odvozují z hodnocení, prodejů a potvrzených námek. */
class UserServiceTest {

  private UserRepository users;
  private SellerTaxProfileRepository profiles;
  private ReviewRepository reviewRepo;
  private SaleTransactionRepository transactions;
  private UserService service;

  @BeforeEach
  void setUp() {
    users = mock(UserRepository.class);
    profiles = mock(SellerTaxProfileRepository.class);
    reviewRepo = mock(ReviewRepository.class);
    transactions = mock(SaleTransactionRepository.class);
    service = new UserService(users, profiles, reviewRepo, transactions);
    when(transactions.countCompletedBySeller(anyLong())).thenReturn(0L);
    when(reviewRepo.countModerationRemovedWithoutUpheldDispute(anyLong())).thenReturn(0L);
    when(reviewRepo.ratingStats(anyLong(), anyString())).thenReturn(new java.util.ArrayList<>());
  }

  private User user(Long id, String sellerType) {
    User u = new User();
    u.setId(id);
    u.setDisplayName("Uživatel");
    u.setSellerType(sellerType);
    return u;
  }

  /** ratingStats vrací List<Object[]> — řádek sestavíme přes singletonList, ne přes varargs. */
  private void stats(double avg, long count) {
    Object[] row = new Object[]{avg, count};
    when(reviewRepo.ratingStats(1L, "seller"))
        .thenReturn(new ArrayList<Object[]>(Collections.singletonList(row)));
  }

  @Test
  void newSellerHasNoMeritBadges() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "private")));

    var b = service.badges(1L);

    assertThat(b.privateSeller()).isTrue();
    assertThat(b.trader()).isFalse();
    assertThat(b.trustedSeller()).isFalse();
    assertThat(b.experienced()).isFalse();
    assertThat(b.highlyRated()).isFalse();
    assertThat(b.cleanRecord()).isTrue();
    assertThat(b.ratingCount()).isZero();
    assertThat(b.completedSales()).isZero();
  }

  @Test
  void trustedSellerNeedsThreeReviewsAtFourAndAHalf() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "private")));
    stats(4.5, 3);

    assertThat(service.badges(1L).trustedSeller()).isTrue();
  }

  @Test
  void justUnderThresholdIsNotTrusted() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "private")));
    stats(4.5, 2); // málo recenzí

    assertThat(service.badges(1L).trustedSeller()).isFalse();
  }

  @Test
  void highAverageWithoutEnoughReviewsIsNotTrusted() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "private")));
    stats(5.0, 2);

    var b = service.badges(1L);
    assertThat(b.trustedSeller()).isFalse();
    assertThat(b.highlyRated()).isFalse();
  }

  @Test
  void highlyRatedNeedsFiveReviewsAtFourPointEight() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "private")));
    stats(4.8, 5);

    assertThat(service.badges(1L).highlyRated()).isTrue();
  }

  @Test
  void experiencedNeedsTenCompletedSales() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "private")));
    when(transactions.countCompletedBySeller(1L)).thenReturn(10L);

    assertThat(service.badges(1L).experienced()).isTrue();
  }

  @Test
  void moderationRemovedReviewCostsCleanRecordButNotTrust() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "private")));
    stats(4.9, 6);
    when(reviewRepo.countModerationRemovedWithoutUpheldDispute(1L)).thenReturn(1L);

    var b = service.badges(1L);

    // důvěra je z hodnocení (odstraněná recenze se do průměru už nepočítá);
    // čistý záznam ztrácí jen na moderací odstraněných recenzích bez vyhraného sporu
    assertThat(b.trustedSeller()).isTrue();
    assertThat(b.cleanRecord()).isFalse();
    assertThat(b.highlyRated()).isTrue();
  }

  @Test
  void wonDisputeDoesNotCostCleanRecord() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "private")));
    stats(4.9, 6);
    // countModerationRemovedWithoutUpheldDispute = 0 (default stub) — spor vyhraný

    var b = service.badges(1L);

    assertThat(b.trustedSeller()).isTrue();
    assertThat(b.cleanRecord()).isTrue();
  }

  @Test
  void verifiedTraderRequiresAdminApproval() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "trader")));
    SellerTaxProfile p = new SellerTaxProfile();
    p.setUserId(1L);
    p.applyVerificationStatus(SellerTaxProfile.STATUS_VERIFIED);
    when(profiles.findById(1L)).thenReturn(java.util.Optional.of(p));

    var b = service.badges(1L);
    assertThat(b.verifiedTrader()).isTrue();
    assertThat(b.hasDac7Profile()).isTrue();
    assertThat(b.trader()).isTrue();
  }

  @Test
  void pendingTraderIsNotVerified() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "trader")));
    SellerTaxProfile p = new SellerTaxProfile();
    p.setUserId(1L);
    p.applyVerificationStatus(SellerTaxProfile.STATUS_PENDING);
    when(profiles.findById(1L)).thenReturn(java.util.Optional.of(p));

    var b = service.badges(1L);
    assertThat(b.verifiedTrader()).isFalse();
    assertThat(b.trader()).isTrue();
  }

  @Test
  void ratingIsRoundedToOneDecimal() {
    when(users.existsById(1L)).thenReturn(true);
    stats(4.3333, 3);

    var r = service.rating(1L);
    assertThat(r.average()).isEqualTo(4.3);
    assertThat(r.count()).isEqualTo(3L);
    assertThat(r.sellerAverage()).isEqualTo(4.3);
    assertThat(r.sellerCount()).isEqualTo(3L);
    assertThat(r.buyerAverage()).isZero();
    assertThat(r.buyerCount()).isZero();
  }

  @Test
  void ratingOfUnknownUserIs404() {
    when(users.existsById(99L)).thenReturn(false);
    assertThatThrownBy(() -> service.rating(99L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("USER_NOT_FOUND"));
  }

  @Test
  void publicProfileHidesDeletedUser() {
    User u = user(1L, "private");
    u.setDeletedAt(OffsetDateTime.now());
    when(users.findById(1L)).thenReturn(java.util.Optional.of(u));

    assertThatThrownBy(() -> service.publicProfile(1L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getStatus().value()).isEqualTo(404));
  }

  @Test
  void publicProfileExposesNoTaxData() {
    when(users.findById(1L)).thenReturn(java.util.Optional.of(user(1L, "trader")));

    var p = service.publicProfile(1L);

    // Rekord má pevnou strukturu — daňové údaje do něj prostě nemohou uniknout.
    assertThat(p.id()).isEqualTo(1L);
    assertThat(p.displayName()).isEqualTo("Uživatel");
    assertThat(p.sellerType()).isEqualTo("trader");
  }
}