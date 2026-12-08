package cz.bazar.crypto.envelope;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.OffsetDateTime;

/**
 * Zabalená data encryption key (DEK). Plaintext DEK existuje jen zabalený tady
 * a v paměti aplikace (cache s TTL). KEK (master key) žije ve Vaultu a nikdy
 * sem není uložen.
 *
 * <p>Bloby v {@code seller_tax_profile} mají hlavičku [key_id 8B][IV 12B][ct+tag],
 * takže každý sloupec nese svou verzi DEK-em — rotace je proto možná bez výpadku.
 */
@Entity
@Table(name = "data_encryption_keys")
@Getter
@Setter
public class DataEncryptionKey {
  public static final String DOMAIN = "seller_profile";

  public static final String STATUS_ACTIVE = "active";
  public static final String STATUS_RETIRED = "retired";
  public static final String STATUS_DESTROYED = "destroyed";

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false)
  private String domain = DOMAIN;

  /** Zabalený DEK (Vault transit ciphertext), NIKDY plaintext. */
  @Column(name = "wrapped_dek", nullable = false)
  private byte[] wrappedDek;

  @Column(nullable = false)
  private String status = STATUS_ACTIVE;

  /** Z jakého DEK-u byl tento rotován (pro audit/lineage). */
  @Column(name = "rotated_from")
  private Long rotatedFrom;

  @Column(name = "created_at", nullable = false)
  private OffsetDateTime createdAt = OffsetDateTime.now();
}