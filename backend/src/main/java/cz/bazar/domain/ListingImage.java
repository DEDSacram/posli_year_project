package cz.bazar.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

@Setter
@Getter
@Entity
@Table(name = "listing_images")
public class ListingImage {
  @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;
  @Column(name = "listing_id", nullable = false)
  private Long listingId;
  @Column(nullable = false)
  private byte[] data;
  @Column(nullable = false)
  private String mime;
  @Column(name = "sort_order", nullable = false)
  private int sortOrder = 0;

  /** Náhled do seznamů (max 320 px, JPEG) — null u fotek nahraných před migrací V17. */
  @Column(name = "thumb_data")
  private byte[] thumbData;

  /** Střední fotka inzerátu (max 1280 px, JPEG) — null jako u thumb. */
  @Column(name = "medium_data")
  private byte[] mediumData;

  /** Rozměry plné fotky (pro aspect-ratio na frontendu); null u starých řádků. */
  private Integer width;
  private Integer height;

}
