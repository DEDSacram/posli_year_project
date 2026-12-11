package cz.bazar.repository;

import cz.bazar.domain.Listing;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.List;
import java.util.Optional;
import org.springframework.data.domain.Pageable;

public interface ListingRepository extends JpaRepository<Listing, Long> {
  /** Řádkový zámek — serializuje rezervace/dokončení jednoho inzerátu. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select l from Listing l where l.id = :id")
  Optional<Listing> findByIdForUpdate(@Param("id") Long id);

  List<Listing> findByStatusOrderByIdDesc(String status, Pageable pageable);
  List<Listing> findByStatusAndIdLessThanOrderByIdDesc(String status, Long cursor, Pageable pageable);
  List<Listing> findBySellerIdOrderByIdDesc(Long sellerId, Pageable pageable);
  List<Listing> findBySellerId(Long sellerId);
  List<Listing> findBySellerIdAndStatusNotOrderByIdDesc(Long sellerId, String status, Pageable pageable);
  List<Listing> findBySellerIdAndStatusNotAndIdLessThanOrderByIdDesc(Long sellerId, String status, Long cursor, Pageable pageable);
  List<Listing> findByStatusAndCategory(String status, String category, Pageable pageable);
}
