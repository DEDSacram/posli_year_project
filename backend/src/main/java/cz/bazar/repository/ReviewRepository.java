package cz.bazar.repository;

import cz.bazar.domain.Review;
import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface ReviewRepository extends JpaRepository<Review, Long> {
  Optional<Review> findByTransactionIdAndReviewerId(Long transactionId, Long reviewerId);
  boolean existsByTransactionId(Long transactionId);
  boolean existsByTransactionIdAndReviewerId(Long transactionId, Long reviewerId);
  List<Review> findByTransactionIdInAndReviewerId(java.util.Collection<Long> transactionIds, Long reviewerId);

  List<Review> findByRevieweeIdAndRevieweeRoleAndModerationStatusOrderByIdDesc(
      Long revieweeId, String revieweeRole, String status, Pageable p);
  List<Review> findByRevieweeIdAndRevieweeRoleAndModerationStatusAndIdLessThanOrderByIdDesc(
      Long revieweeId, String revieweeRole, String status, Long cursor, Pageable p);
  List<Review> findByRevieweeIdAndRevieweeRoleOrderByIdDesc(Long revieweeId, String revieweeRole, Pageable p);

  @Query("select coalesce(avg(r.rating), 0), count(r) from Review r "
      + "where r.revieweeId = :userId and r.revieweeRole = :role and r.moderationStatus = 'visible'")
  List<Object[]> ratingStats(Long userId, @Param("role") String role);

  /** Počet odstraněných hodnocení (moderace nebo potvrzená námitka) — pro odznaky. */
  List<Review> findByRevieweeIdOrderByIdDesc(Long revieweeId, Pageable p);

  List<Review> findByReviewerIdOrderByIdDesc(Long reviewerId, Pageable p);

  List<Review> findByTransactionIdIn(java.util.Collection<Long> transactionIds);

  /**
   * Počet recenzí uživatele odstraněných moderací, u nichž NEBYLA potvrzena
   * námitka prodejce — úspěšně napadnuté (nespravedlivé) recenze se do „čistého
   * záznamu“ nepočítají. Počítá jen recenze, kde je uživatel v roli prodejce.
   */
  @Query("select count(r) from Review r where r.revieweeId = :userId and r.moderationStatus = 'removed' "
      + "and r.revieweeRole = 'seller' "
      + "and not exists (select 1 from ReviewDispute d where d.reviewId = r.id and d.status = 'upheld')")
  long countModerationRemovedWithoutUpheldDispute(@Param("userId") Long userId);
}
