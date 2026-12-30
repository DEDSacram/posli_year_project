package cz.bazar.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.OffsetDateTime;

@Setter
@Getter
@Entity
@Table(name = "kyc_documents")
public class KycDocument {
  public static final String STATUS_LIVE = "live";
  public static final String STATUS_ARCHIVED = "archived";
  public static final String STATUS_DELETED = "deleted";

  @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;
  @Column(name = "user_id", nullable = false)
  private Long userId;
  /** Envelope-šifrovaný obsah dokumentu (AES-256-GCM, klíč dle key_id). */
  @Column(name = "content_enc")
  private byte[] contentEnc;
  @Column(nullable = false)
  private String sha256;
  @Column(nullable = false)
  private String mime;
  @Column(name = "size_bytes", nullable = false)
  private long sizeBytes;
  @Column(name = "key_id")
  private Long keyId;
  @Column(nullable = false)
  private String status = STATUS_LIVE;
  @Column(name = "created_at")
  private OffsetDateTime createdAt;
  @Column(name = "archived_at")
  private OffsetDateTime archivedAt;
  @Column(name = "retention_until")
  private OffsetDateTime retentionUntil;
  @Column(name = "deleted_at")
  private OffsetDateTime deletedAt;
}
