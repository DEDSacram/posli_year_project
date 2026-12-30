package cz.bazar.scheduler;

import cz.bazar.service.ReservationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;

/** Pravidelně uklízí rezervace, kterým vypršelo TTL (pending 48 h, confirmed 7 dní). */
@Slf4j
@Component
@RequiredArgsConstructor
public class ReservationExpiryScheduler {
  private final ReservationService reservations;

  @Scheduled(fixedDelayString = "${app.reservations.expiry-scan-ms:600000}",
      initialDelayString = "${app.reservations.expiry-scan-ms:600000}")
  public void expireOverdue() {
    int expired = reservations.expireOverdue(OffsetDateTime.now());
    if (expired > 0) log.info("Expired reservations: {}", expired);
  }
}
