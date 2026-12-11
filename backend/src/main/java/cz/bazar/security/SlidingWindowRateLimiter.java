package cz.bazar.security;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Klouzavé okno nad in-memory deky časových razítek.
 * Počet sledovaných klíčů je omezený: při překročení {@code maxKeys} se zametou
 * buckety, jejichž nejstarší záznam už je mimo okno (jinak by mapa rostla donekonečna).
 */
final class SlidingWindowRateLimiter {
  private final ConcurrentHashMap<String, Deque<Long>> buckets = new ConcurrentHashMap<>();
  private final int maxKeys;

  SlidingWindowRateLimiter(int maxKeys) {
    this.maxKeys = maxKeys;
  }

  /** @return true, pokud je požadavek v limitu (a byl zaznamenán). */
  boolean tryAcquire(String key, int max, long windowMs) {
    if (max <= 0) return false;
    String k = key == null ? "unknown" : key;
    long now = System.currentTimeMillis();
    Deque<Long> q = buckets.computeIfAbsent(k, x -> new ArrayDeque<>());
    boolean acquired;
    synchronized (q) {
      while (!q.isEmpty() && now - q.peekFirst() > windowMs) q.pollFirst();
      acquired = q.size() < max;
      if (acquired) q.addLast(now);
    }
    if (buckets.size() > maxKeys) sweep(now, windowMs);
    return acquired;
  }

  private void sweep(long now, long windowMs) {
    buckets.entrySet().removeIf(e -> {
      Deque<Long> q = e.getValue();
      synchronized (q) {
        return q.isEmpty() || now - q.peekFirst() > windowMs;
      }
    });
  }

  int trackedKeys() {
    return buckets.size();
  }
}
