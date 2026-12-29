package cz.bazar.domain;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

@Setter
@Getter
@Entity
@Table(name = "messages")
public class ChatMessage {
  public static final String KIND_USER = "user";
  public static final String KIND_OFFER = "offer";
  public static final String KIND_SYSTEM = "system";
  public static final String OFFER_PENDING = "pending";
  public static final String OFFER_ACCEPTED = "accepted";
  public static final String OFFER_REJECTED = "rejected";

  @Id @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;
  @Column(name = "conversation_id", nullable = false)
  private Long conversationId;
  @Column(name = "sender_id", nullable = false)
  private Long senderId;
  @Column(name = "body_text", nullable = false, length = 8192)
  private String bodyText;
  @Column(name = "sent_at")
  private OffsetDateTime sentAt;
  /** user | offer | system — systémové zprávy jsou události obchodu. */
  @Column(nullable = false)
  private String kind = KIND_USER;
  @Column(name = "offer_price_czk", precision = 11, scale = 2)
  private BigDecimal offerPriceCzk;
  @Column(name = "offer_status")
  private String offerStatus;
  @Column(name = "offer_accepted_at")
  private OffsetDateTime offerAcceptedAt;

}
