package cz.bazar.repository;

import cz.bazar.domain.RefreshToken;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface RefreshTokenRepository extends JpaRepository<RefreshToken, Long> {
  Optional<RefreshToken> findByJti(String jti);
  List<RefreshToken> findByFamilyId(String familyId);
  List<RefreshToken> findByUserId(Long userId);

  /** Řádkový zámek pro bezpečnou rotaci při souběžných požadavcích. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select t from RefreshToken t where t.jti = :jti")
  Optional<RefreshToken> findByJtiForUpdate(@Param("jti") String jti);
}
