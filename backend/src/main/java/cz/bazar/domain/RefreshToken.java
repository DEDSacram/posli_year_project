package cz.bazar.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.OffsetDateTime;

/**
 * Evidence vydaného refresh tokenu (jen hash, nikdy token samotný).
 * Slouží k rotaci, odvolání při odhlášení a detekci reuse ukradeného tokenu
 * (rodina tokenů — family_id).
 */
@Setter
@Getter
@Entity
@Table(name = "refresh_tokens")
public class RefreshToken {
  @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;
  @Column(name = "user_id", nullable = false)
  private Long userId;
  @Column(nullable = false, unique = true)
  private String jti;
  @Column(name = "token_hash", nullable = false)
  private String tokenHash;
  @Column(name = "family_id", nullable = false)
  private String familyId;
  @Column(name = "expires_at", nullable = false)
  private OffsetDateTime expiresAt;
  @Column(name = "revoked_at")
  private OffsetDateTime revokedAt;
  @Column(name = "replaced_by_jti")
  private String replacedByJti;
  @Column(name = "created_at")
  private OffsetDateTime createdAt;
}
