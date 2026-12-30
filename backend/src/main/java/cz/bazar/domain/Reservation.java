package cz.bazar.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/**
 * Rezervace inzerátu konkrétním kupcem. Není to obchod — ten vzniká až
 * dokončením potvrzené rezervace (viz {@link SaleTransaction}).
 */
@Setter
@Getter
@Entity
@Table(name = "reservations")
public class Reservation {
  public static final String PENDING = "pending";
  public static final String CONFIRMED = "confirmed";
  public static final String CANCELLED = "cancelled";
  public static final String EXPIRED = "expired";
  public static final String COMPLETED = "completed";

  @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;
  @Column(name = "listing_id", nullable = false)
  private Long listingId;
  @Column(name = "buyer_id", nullable = false)
  private Long buyerId;
  @Column(name = "seller_id", nullable = false)
  private Long sellerId;
  @Column(name = "price_czk", nullable = false, precision = 11, scale = 2)
  private BigDecimal priceCzk;
  @Column(nullable = false)
  private String status = PENDING;
  @Column(name = "seller_type_snapshot", nullable = false)
  private String sellerTypeSnapshot;
  @Column(name = "created_at", nullable = false)
  private OffsetDateTime createdAt;
  @Column(name = "confirmed_at")
  private OffsetDateTime confirmedAt;
  @Column(name = "expires_at")
  private OffsetDateTime expiresAt;
  @Column(name = "closed_at")
  private OffsetDateTime closedAt;
}
