package cz.bazar.repository;

import cz.bazar.domain.KycDocument;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.OffsetDateTime;
import java.util.List;

public interface KycDocumentRepository extends JpaRepository<KycDocument, Long> {
  List<KycDocument> findByUserIdAndStatusOrderByIdDesc(Long userId, String status);
  List<KycDocument> findByUserIdAndStatus(Long userId, String status);
  List<KycDocument> findByUserId(Long userId);
  List<KycDocument> findByStatusAndRetentionUntilBefore(String status, OffsetDateTime cutoff);
  boolean existsByUserIdAndStatus(Long userId, String status);
}
