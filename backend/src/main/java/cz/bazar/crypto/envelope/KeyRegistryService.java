package cz.bazar.crypto.envelope;

import cz.bazar.crypto.AesGcmService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Správa DEK-ů. Live doména {@code seller_profile} má jeden aktivní klíč
 * (každoroční rotace); DAC7 archiv používá jeden klíč na roční cohort
 * ({@code dac7_archive}, cohort = rok). Zničený klíč už nikdy nic nedešifruje.
 */
@Slf4j
@Service
public class KeyRegistryService {
  public static final String DOMAIN = DataEncryptionKey.DOMAIN;
  public static final String ARCHIVE_DOMAIN = DataEncryptionKey.ARCHIVE_DOMAIN;

  private final DataEncryptionKeyRepository repo;
  private final KekProvider kekProvider;
  private final long cacheTtlSeconds;

  /** key_id → (DEK, expirace). */
  private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

  private record Cached(byte[] dek, Instant expiresAt) {}

  public KeyRegistryService(DataEncryptionKeyRepository repo, KekProvider kekProvider,
      @Value("${app.encryption.dek-cache-ttl-seconds:300}") long cacheTtlSeconds) {
    this.repo = repo;
    this.kekProvider = kekProvider;
    this.cacheTtlSeconds = cacheTtlSeconds;
  }

  /** Bootstrap prvního live DEK-u při startu aplikace — bez něj nelze šifrovat. */
  @EventListener(ApplicationReadyEvent.class)
  @Order(1)
  public void bootstrapOnStartup() {
    try {
      bootstrap();
    } catch (Exception e) {
      log.error("Bootstrap DEK při startu selhal: {}", e.getMessage(), e);
    }
  }

  @Transactional
  public synchronized void bootstrap() {
    bootstrap(DOMAIN, "");
  }

  private DataEncryptionKey createActive(String domain, String cohort, Long rotatedFrom) {
    byte[] dek = AesGcmService.generateKey();
    byte[] wrapped = kekProvider.wrap(dek);
    DataEncryptionKey k = new DataEncryptionKey();
    k.setDomain(domain);
    k.setCohort(cohort);
    k.setWrappedDek(wrapped);
    k.setStatus(DataEncryptionKey.STATUS_ACTIVE);
    k.setRotatedFrom(rotatedFrom);
    return repo.save(k);
  }

  private void bootstrap(String domain, String cohort) {
    if (repo.countByDomainAndCohortAndStatus(domain, cohort, DataEncryptionKey.STATUS_ACTIVE) > 0) return;
    DataEncryptionKey saved = createActive(domain, cohort, null);
    log.info("Bootstrap DEK: vložen první aktivní DEK id={} domain={} cohort={} (KEK: {}).",
        saved.getId(), domain, cohort, kekProvider.name());
  }

  /** Aktivní live DEK (key_id + plaintext v paměti). Vyžaduje bootstrap. */
  @Transactional
  public ActiveKey getActiveKey() {
    return getActiveKey(DOMAIN, "");
  }

  private ActiveKey getActiveKey(String domain, String cohort) {
    return repo.findFirstByDomainAndCohortAndStatusOrderByIdDesc(domain, cohort, DataEncryptionKey.STATUS_ACTIVE)
        .map(this::of)
        .orElseThrow(() -> new IllegalStateException(
            "Žádný aktivní DEK pro doménu " + domain + " cohort=" + cohort + " — nebyl proveden bootstrap."));
  }

  /** Aktivní DAC7 cohort klíč pro daný rok; vytvoří se líně při prvním zápisu. */
  @Transactional
  public synchronized ActiveKey getOrCreateArchiveKey(int year) {
    String cohort = String.valueOf(year);
    var existing = repo.findFirstByDomainAndCohortAndStatusOrderByIdDesc(
        ARCHIVE_DOMAIN, cohort, DataEncryptionKey.STATUS_ACTIVE);
    if (existing.isPresent()) return of(existing.get());
    DataEncryptionKey saved = createActive(ARCHIVE_DOMAIN, cohort, null);
    log.info("Vytvořen DAC7 archive DEK id={} cohort={} (KEK: {}).", saved.getId(), cohort, kekProvider.name());
    return of(saved);
  }

  private ActiveKey of(DataEncryptionKey k) {
    return new ActiveKey(k.getId(), getKey(k.getId()), k.getWrappedDek());
  }

  /** DEK podle key_id — cache (TTL), pak unwrap přes KEK. Zničený klíč selže. */
  public byte[] getKey(long keyId) {
    Cached c = cache.get(keyId);
    if (c != null && c.expiresAt().isAfter(Instant.now())) return c.dek();
    DataEncryptionKey row = repo.findById(keyId)
        .orElseThrow(() -> new IllegalStateException("DEK id=" + keyId + " neexistuje v data_encryption_keys."));
    if (DataEncryptionKey.STATUS_DESTROYED.equals(row.getStatus()) || row.getWrappedDek() == null) {
      cache.remove(keyId);
      throw new IllegalStateException("DEK id=" + keyId + " byl kryptograficky zničen.");
    }
    byte[] dek = kekProvider.unwrap(row.getWrappedDek());
    cache.put(keyId, new Cached(dek, Instant.now().plusSeconds(cacheTtlSeconds)));
    return dek;
  }

  /** Je key_id platný, aktivní/retired (ne zničený) záznam DEK? */
  public boolean keyExists(long keyId) {
    return repo.findById(keyId)
        .map(k -> !DataEncryptionKey.STATUS_DESTROYED.equals(k.getStatus()) && k.getWrappedDek() != null)
        .orElse(false);
  }

  /**
   * Roční rotace live DEK: nový aktivní klíč, starý retired. Data se nepřešifrovávají
   * (blob nese key_id). DAC7 archive klíče se tímto netknou.
   */
  @Transactional
  public synchronized long rotateDek() {
    bootstrap();
    long oldId = getActiveKey().id();
    repo.findFirstByDomainAndCohortAndStatusOrderByIdDesc(DOMAIN, "", DataEncryptionKey.STATUS_ACTIVE)
        .ifPresent(old -> {
          old.setStatus(DataEncryptionKey.STATUS_RETIRED);
          repo.saveAndFlush(old);
        });
    DataEncryptionKey fresh = createActive(DOMAIN, "", oldId);
    cache.remove(oldId);
    log.info("Rotace DEK: nový aktivní DEK id={} (z {}), KEK: {}.", fresh.getId(), oldId, kekProvider.name());
    return fresh.getId();
  }

  /**
   * Kryptografické vymazání: wrapped DEK se smaže z DB, klíč se označí destroyed
   * a odstraní z cache. Data šifrovaná tímto klíčem jsou nevratně nečitelná.
   */
  @Transactional
  public synchronized void destroyKey(long keyId) {
    DataEncryptionKey k = repo.findById(keyId)
        .orElseThrow(() -> new IllegalStateException("DEK id=" + keyId + " neexistuje."));
    if (DataEncryptionKey.STATUS_DESTROYED.equals(k.getStatus())) return;
    k.setStatus(DataEncryptionKey.STATUS_DESTROYED);
    k.setWrappedDek(null);
    k.setDestroyedAt(OffsetDateTime.now());
    repo.save(k);
    cache.remove(keyId);
    log.info("DEK id={} kryptograficky zničen (domain={}, cohort={}).", keyId, k.getDomain(), k.getCohort());
  }

  /** Stav pro admin/status endpoint. */
  public Map<String, Object> status() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("kekProvider", kekProvider.name());
    try {
      ActiveKey a = getActiveKey();
      m.put("activeKeyId", a.id());
    } catch (IllegalStateException e) {
      m.put("activeKeyId", null);
      m.put("bootstrapNeeded", true);
    }
    m.put("cacheTtlSeconds", cacheTtlSeconds);
    m.put("activeCount", repo.countByDomainAndCohortAndStatus(DOMAIN, "", DataEncryptionKey.STATUS_ACTIVE));
    m.put("retiredCount", repo.countByDomainAndCohortAndStatus(DOMAIN, "", DataEncryptionKey.STATUS_RETIRED));
    long archiveActive = repo.findByStatus(DataEncryptionKey.STATUS_ACTIVE).stream()
        .filter(k -> ARCHIVE_DOMAIN.equals(k.getDomain())).count();
    long archiveDestroyed = repo.findByStatus(DataEncryptionKey.STATUS_DESTROYED).stream()
        .filter(k -> ARCHIVE_DOMAIN.equals(k.getDomain())).count();
    m.put("archiveActiveKeys", archiveActive);
    m.put("archiveDestroyedKeys", archiveDestroyed);
    return m;
  }

  /** Aktivní klíč: id + plaintext (jen do paměti) + zabalená podoba pro audit. */
  public record ActiveKey(long id, byte[] dek, byte[] wrappedDek) {}
}
