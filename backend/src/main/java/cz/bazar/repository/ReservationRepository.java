package cz.bazar.repository;

import cz.bazar.domain.Reservation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {
  List<Reservation> findByListingIdAndStatus(Long listingId, String status);

  List<Reservation> findByListingIdAndStatusIn(Long listingId, Collection<String> statuses);

  List<Reservation> findByListingIdInAndStatus(Collection<Long> listingIds, String status);

  Optional<Reservation> findFirstByListingIdAndBuyerIdAndStatusInOrderByIdDesc(
      Long listingId, Long buyerId, Collection<String> statuses);

  boolean existsByListingIdAndStatus(Long listingId, String status);

  List<Reservation> findByBuyerIdAndStatusInOrderByIdDesc(Long buyerId, Collection<String> statuses);

  List<Reservation> findBySellerIdAndStatusInOrderByIdDesc(Long sellerId, Collection<String> statuses);

  @Query("select r from Reservation r where (r.buyerId = :userId or r.sellerId = :userId) "
      + "and r.status in :statuses order by r.id desc")
  List<Reservation> findActiveForUser(@Param("userId") Long userId,
                                      @Param("statuses") Collection<String> statuses);

  List<Reservation> findByStatusInAndExpiresAtBefore(Collection<String> statuses, OffsetDateTime now);

  long countByBuyerIdAndStatus(Long buyerId, String status);

  long countBySellerIdAndStatus(Long sellerId, String status);

  long countByBuyerIdAndStatusIn(Long buyerId, Collection<String> statuses);

  long countBySellerIdAndStatusIn(Long sellerId, Collection<String> statuses);

  List<Reservation> findByListingIdInAndStatusIn(Collection<Long> listingIds, Collection<String> statuses);
}
