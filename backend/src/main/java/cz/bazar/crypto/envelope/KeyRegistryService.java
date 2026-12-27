package cz.bazar.crypto.envelope;

import cz.bazar.crypto.AesGcmService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Správa DEK-ů pro doménu {@code seller_profile}: bootstrap prvního klíče,
 * čtení aktivního DEK-u (cache s TTL), rotace a archivace.
 *
 * <p>DEK se drží v paměti keyed podle {@code key_id} s expirací (výchozí TTL
 * 5 minut) — každý encrypt/decrypt by jinak volal Vault, což je síťový hovor.
 * Rotace zveřejní nový DEK; staré bloby mají ve svém hlavičce own key_id,
 * takže se dál dešifrují starým DEK-em z cache/DB (žádný lockstep).
 */
@Slf4j
@Service
public class KeyRegistryService {
  public static final String DOMAIN = DataEncryptionKey.DOMAIN;

  private final DataEncryptionKeyRepository repo;
  private final KekProvider kekProvider;
  private final long cacheTtlSeconds;

  /** key_id → (DEK, expirace). */
  private final Map<Long, Cached> cache = new ConcurrentHashMap<>();

  private record Cached(byte[] dek, java.time.Instant expiresAt) {}

  public KeyRegistryService(DataEncryptionKeyRepository repo, KekProvider kekProvider,
      @Value("${app.encryption.dek-cache-ttl-seconds:300}") long cacheTtlSeconds) {
    this.repo = repo;
    this.kekProvider = kekProvider;
    this.cacheTtlSeconds = cacheTtlSeconds;
  }

  /** Bootstrap prvního DEK-u při startu aplikace — bez aktivního DEK nelze šifrovat. */
  @EventListener(ApplicationReadyEvent.class)
  @Order(1)
  public void bootstrapOnStartup() {
    try {
      bootstrap();
    } catch (Exception e) {
      log.error("Bootstrap DEK při startu selhal: {}", e.getMessage(), e);
    }
  }

  /**
   * Bootstrap prvního DEK-u: pokud žádný aktivní klíč neexistuje, vygeneruje se
   * 32B náhodný DEK, zabali přes KEK a vloží jako aktivní. Volá se při startu
   * aplikace i před rotací DEK — bez toho nelze nic zašifrovat.
   */
  @Transactional
  public synchronized void bootstrap() {
    if (repo.countByDomainAndStatus(DOMAIN, DataEncryptionKey.STATUS_ACTIVE) > 0) return;
    byte[] dek = AesGcmService.generateKey();
    byte[] wrapped = kekProvider.wrap(dek);
    DataEncryptionKey k = new DataEncryptionKey();
    k.setDomain(DOMAIN);
    k.setWrappedDek(wrapped);
    k.setStatus(DataEncryptionKey.STATUS_ACTIVE);
    DataEncryptionKey saved = repo.save(k);
    log.info("Bootstrap DEK: vložen první aktivní DEK id={} (KEK: {}).", saved.getId(), kekProvider.name());
  }

  /** Aktivní DEK (key_id + plaintext v paměti). Vyžaduje bootstrap. */
  @Transactional
  public ActiveKey getActiveKey() {
    return repo.findFirstByDomainAndStatusOrderByIdDesc(DOMAIN, DataEncryptionKey.STATUS_ACTIVE)
        .map(k -> of(k))
        .orElseThrow(() -> new IllegalStateException(
            "Žádný aktivní DEK pro doménu " + DOMAIN + " — nebyl proveden bootstrap."));
  }

  private ActiveKey of(DataEncryptionKey k) {
    return new ActiveKey(k.getId(), getKey(k.getId()), k.getWrappedDek());
  }

  /**
   * DEK podle key_id — cache (TTL), pak SELECT wrapped_dek + unwrap přes KEK.
   * Volá se i pro staré (retired) verze při dešifrování dosud ne migrovaných blobů.
   */
  public byte[] getKey(long keyId) {
    Cached c = cache.get(keyId);
    if (c != null && c.expiresAt().isAfter(java.time.Instant.now())) return c.dek(); // HIT
    byte[] wrapped = repo.findById(keyId)
        .orElseThrow(() -> new IllegalStateException("DEK id=" + keyId + " neexistuje v data_encryption_keys."))
        .getWrappedDek();
    byte[] dek = kekProvider.unwrap(wrapped); // 1× volání do Vaultu (MISS)
    cache.put(keyId, new Cached(dek, java.time.Instant.now().plusSeconds(cacheTtlSeconds)));
    return dek;
  }

  /** Je key_id platný záznam DEK? (detekce, zda blob používá envelope formát) */
  public boolean keyExists(long keyId) {
    return cache.containsKey(keyId) || repo.existsById(keyId);
  }

  /**
   * Rotace DEK: nový DEK se stane aktivním, starý se archivuje jako retired.
   * Data se NEPŘEŠIFŘUJOU — staré bloby dál nesou key_id ve svém hlavičce.
   * Voleno administrátorem přes admin endpoint.
   */
  @Transactional
  public long rotateDek() {
    bootstrap();
    long oldId = getActiveKey().id();
    byte[] dek = AesGcmService.generateKey();
    byte[] wrapped = kekProvider.wrap(dek);

    // starý DEK archivovat PŘED vložením nového (partial unique index na active).
    // saveAndFlush je povinný: Hibernate jinak provede INSERT nového active DŘÍV
    // než UPDATE starého na 'retired' → falluje unique index.
    repo.findFirstByDomainAndStatusOrderByIdDesc(DOMAIN, DataEncryptionKey.STATUS_ACTIVE)
        .ifPresent(old -> {
          old.setStatus(DataEncryptionKey.STATUS_RETIRED);
          repo.saveAndFlush(old);
        });

    DataEncryptionKey fresh = new DataEncryptionKey();
    fresh.setDomain(DOMAIN);
    fresh.setWrappedDek(wrapped);
    fresh.setStatus(DataEncryptionKey.STATUS_ACTIVE);
    fresh.setRotatedFrom(oldId);
    long newId = repo.save(fresh).getId();
    cache.remove(oldId); // plaintext starého DEK už nepotřebujeme držet
    log.info("Rotace DEK: nový aktivní DEK id={} (z {}), KEK: {}.", newId, oldId, kekProvider.name());
    return newId;
  }

  /** Stav pro admin/status endpoint. */
  public Map<String, Object> status() {
    Map<String, Object> m = new java.util.LinkedHashMap<>();
    m.put("kekProvider", kekProvider.name());
    try {
      ActiveKey a = getActiveKey();
      m.put("activeKeyId", a.id());
    } catch (IllegalStateException e) {
      m.put("activeKeyId", null);
      m.put("bootstrapNeeded", true);
    }
    m.put("cacheTtlSeconds", cacheTtlSeconds);
    m.put("activeCount", repo.countByDomainAndStatus(DOMAIN, DataEncryptionKey.STATUS_ACTIVE));
    m.put("retiredCount", repo.countByDomainAndStatus(DOMAIN, DataEncryptionKey.STATUS_RETIRED));
    return m;
  }

  /** Aktivní DEK: id + plaintext (jen do paměti!) + zabalená podoba pro audit. */
  public record ActiveKey(long id, byte[] dek, byte[] wrappedDek) {}
}