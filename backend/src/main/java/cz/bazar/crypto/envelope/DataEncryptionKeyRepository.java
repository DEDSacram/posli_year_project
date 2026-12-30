package cz.bazar.crypto.envelope;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DataEncryptionKeyRepository extends JpaRepository<DataEncryptionKey, Long> {
  /** Poslední (nejnovější) zadaný stav pro doménu a cohort. */
  Optional<DataEncryptionKey> findFirstByDomainAndCohortAndStatusOrderByIdDesc(
      String domain, String cohort, String status);

  long countByDomainAndCohortAndStatus(String domain, String cohort, String status);

  List<DataEncryptionKey> findByDomainAndCohort(String domain, String cohort);

  List<DataEncryptionKey> findByStatus(String status);
}
