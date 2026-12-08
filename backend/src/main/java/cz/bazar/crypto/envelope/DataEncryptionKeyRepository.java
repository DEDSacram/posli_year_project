package cz.bazar.crypto.envelope;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface DataEncryptionKeyRepository extends JpaRepository<DataEncryptionKey, Long> {
  /** Poslední (nejnovější) zadaný stav pro doménu — aktivní nebo archivovaný. */
  Optional<DataEncryptionKey> findFirstByDomainAndStatusOrderByIdDesc(String domain, String status);

  List<DataEncryptionKey> findByDomainAndStatus(String domain, String status);

  long countByDomainAndStatus(String domain, String status);
}