package cz.bazar.scheduler;

import cz.bazar.service.RetentionService;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.OffsetDateTime;

/** Denní spouštěč retenčních pravidel; logika je v {@link RetentionService}. */
@Component
@RequiredArgsConstructor
public class RetentionScheduler {
  private final RetentionService retention;

  @Scheduled(cron = "${app.retention.cron:0 30 2 * * *}")
  public void scheduled() {
    retention.run(OffsetDateTime.now());
  }
}
