package cz.bazar.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.OffsetDateTime;
import java.util.HashSet;
import java.util.Set;

@Setter
@Getter
@Entity
@Table(name = "users")
public class User {
  @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  /** Šifrovaný e-mail (envelope AES-256-GCM). */
  @Column(name = "email_enc")
  private byte[] emailEnc;

  /** HMAC-SHA256 blind index normalizovaného e-mailu pro přesné vyhledávání. */
  @Column(name = "email_bidx")
  private byte[] emailBidx;

  @Column(name = "email_bidx_key_version")
  private Integer emailBidxKeyVersion;

  @Column(name = "password_hash", nullable = false)
  private String passwordHash;

  @Column(name = "display_name", nullable = false)
  private String displayName;

  @Column(name = "seller_type", nullable = false)
  private String sellerType;

  @ElementCollection(fetch = FetchType.EAGER)
  @CollectionTable(name = "user_roles", joinColumns = @JoinColumn(name = "user_id"))
  @Column(name = "role", nullable = false)
  private Set<String> roles = new HashSet<>();

  @Column(name = "created_at")
  private OffsetDateTime createdAt;

  @Column(name = "deleted_at")
  private OffsetDateTime deletedAt;

  @Column(name = "processing_restricted_at")
  private OffsetDateTime processingRestrictedAt;

  /** Blokace administrátorem (odlišná od GDPR soft-delete v deleted_at). */
  @Column(name = "blocked_at")
  private OffsetDateTime blockedAt;

  @Column(name = "block_reason")
  private String blockReason;

  /** Monotónně roste při změně hesla/oprávnění; staré tokeny přestanou platit. */
  @Column(name = "auth_version", nullable = false)
  private long authVersion;

  public boolean isBlocked() { return blockedAt != null; }

  public boolean hasRole(String role) { return roles != null && roles.contains(role); }

  public boolean hasAnyRole(String... candidates) {
    if (roles == null) return false;
    for (String c : candidates) if (roles.contains(c)) return true;
    return false;
  }

  public boolean isAdmin() { return hasRole("ADMIN"); }
}
