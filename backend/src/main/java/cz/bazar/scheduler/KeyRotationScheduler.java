package cz.bazar.scheduler;

import cz.bazar.crypto.envelope.KeyRegistryService;
import cz.bazar.service.AuditService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Roční automatická rotace aktivního live DEK (nová data → nový klíč, stará zůstávají čitelná). */
@Slf4j
@Component
@RequiredArgsConstructor
public class KeyRotationScheduler {
  private final KeyRegistryService keys;
  private final AuditService audit;

  @Scheduled(cron = "${app.encryption.live-rotation-cron:0 0 3 1 1 *}")
  public void rotateLiveDek() {
    try {
      long newId = keys.rotateDek();
      audit.log(null, "ENCRYPTION_ROTATE_DEK", "encryption", newId, "ANNUAL_ROTATION", "live_dek");
      log.info("Roční rotace live DEK dokončena, nový key_id={}", newId);
    } catch (RuntimeException e) {
      log.error("Roční rotace live DEK selhala: {}", e.getMessage(), e);
    }
  }
}
