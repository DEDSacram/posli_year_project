package cz.bazar.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/** TTL rezervací — konfigurovatelné přes {@code app.reservations.*}. */
@ConfigurationProperties(prefix = "app.reservations")
public class ReservationProperties {
  /** Jak dlouho čeká pending rezervace na potvrzení prodejcem. */
  private Duration pendingTtl = Duration.ofHours(48);
  /** Jak dlouho platí potvrzená rezervace do dokončení prodeje. */
  private Duration confirmedTtl = Duration.ofDays(7);

  public Duration getPendingTtl() { return pendingTtl; }
  public void setPendingTtl(Duration pendingTtl) { this.pendingTtl = pendingTtl; }
  public Duration getConfirmedTtl() { return confirmedTtl; }
  public void setConfirmedTtl(Duration confirmedTtl) { this.confirmedTtl = confirmedTtl; }
}
