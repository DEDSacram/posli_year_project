package cz.bazar.service;

import cz.bazar.realtime.RealtimeHub;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Publikuje realtime události až po commitu transakce — klient nesmí dostat
 * zprávu či upozornění, které se v DB kvůli rollbacku neuložilo.
 */
@Service
@RequiredArgsConstructor
public class RealtimeService {
  private final RealtimeHub hub;

  public void sendToUsersAfterCommit(Collection<Long> userIds, String type, Map<String, Object> payload) {
    Map<String, Object> copy = payload == null ? null : new LinkedHashMap<>(payload);
    afterCommit(() -> hub.sendToUsers(userIds, type, copy));
  }

  public void sendToUserAfterCommit(Long userId, String type, Map<String, Object> payload) {
    Map<String, Object> copy = payload == null ? null : new LinkedHashMap<>(payload);
    afterCommit(() -> hub.sendToUser(userId, type, copy));
  }

  private void afterCommit(Runnable action) {
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() {
          action.run();
        }
      });
    } else {
      action.run();
    }
  }
}
