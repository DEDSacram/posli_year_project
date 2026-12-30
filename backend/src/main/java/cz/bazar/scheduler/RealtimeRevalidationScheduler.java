package cz.bazar.scheduler;

import cz.bazar.realtime.RealtimeHub;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Periodicky propojí WebSocket hub s revokačním store — odhlášení, změna hesla,
 * blokace ani mazání účtu tak nezachovají živá WS spojení, která by jinak dál
 * přijímala zprávy a notifikace (dokud by klient sám nepřipojil znovu).
 */
@Component
@RequiredArgsConstructor
public class RealtimeRevalidationScheduler {
  private final RealtimeHub hub;

  @Scheduled(fixedDelayString = "${app.ws.revalidate-interval-ms:30000}")
  public void revalidateSessions() {
    hub.revalidateSessions();
  }
}
