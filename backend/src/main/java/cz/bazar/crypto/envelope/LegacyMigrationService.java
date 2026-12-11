package cz.bazar.crypto.envelope;

import cz.bazar.crypto.AesGcmService;
import cz.bazar.domain.SellerTaxProfile;
import cz.bazar.repository.SellerTaxProfileRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * Jednorázová (idempotentní) migrace dat z globálního klíče (TAX_ENCRYPTION_KEY /
 * starý vývojový klíč) na envelope DEK, a oprava dosud nešifrovaných dokladů
 * totožnosti ({@code id_doc_bytea}).
 *
 * <p><b>Proč je to idempotentní:</b> každý blob se přepíše jen tehdy, když se
 * starým globálem <i>rozluští</i>. Envelope blob (s hlavičkou key_id) se globálem
 * nedešifruje (GCM tag nesouhlasí) → skip. Bez této vlastnosti by double-encryption
 * zničila data; migraci proto lze bezpečně spouštět kolikrát (i po přerušení).
 *
 * <p><b>Kdy běží:</b> automaticky při startu aplikace (příznakem
 * {@code app.encryption.migrate-legacy}, výchozí true) a ručně přes admin endpoint
 * {@code POST /admin/encryption/migrate}.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class LegacyMigrationService {
  private final SellerTaxProfileRepository profiles;
  private final EnvelopeCryptoService envelope;
  private final KeyRegistryService keyRegistry;
  private final AesGcmService legacyCrypto;

  @Value("${app.encryption.migrate-legacy:true}")
  private boolean migrateOnStartup;

  /** 9 šifrovaných textových polí profilu (kromě id_doc, to je binární). */
  private static final List<FieldRef> FIELDS = List.of(
      new FieldRef("fullName", SellerTaxProfile::getFullName, SellerTaxProfile::setFullName),
      new FieldRef("dateOfBirth", SellerTaxProfile::getDateOfBirth, SellerTaxProfile::setDateOfBirth),
      new FieldRef("street", SellerTaxProfile::getStreet, SellerTaxProfile::setStreet),
      new FieldRef("city", SellerTaxProfile::getCity, SellerTaxProfile::setCity),
      new FieldRef("postalCode", SellerTaxProfile::getPostalCode, SellerTaxProfile::setPostalCode),
      new FieldRef("country", SellerTaxProfile::getCountry, SellerTaxProfile::setCountry),
      new FieldRef("taxId", SellerTaxProfile::getTaxId, SellerTaxProfile::setTaxId),
      new FieldRef("ico", SellerTaxProfile::getIco, SellerTaxProfile::setIco),
      new FieldRef("iban", SellerTaxProfile::getIban, SellerTaxProfile::setIban));

  private record FieldRef(String name, Function<SellerTaxProfile, byte[]> getter,
      BiConsumer<SellerTaxProfile, byte[]> setter) {}

  @EventListener(ApplicationReadyEvent.class)
  @Order(1)
  public void onStartup() {
    keyRegistry.bootstrap();
    if (!migrateOnStartup) {
      log.info("Migrace legacy dat vypnuta (app.encryption.migrate-legacy=false).");
      return;
    }
    try {
      Map<String, Object> res = migrateNow();
      log.info("Migrace legacy dat dokončena: {}", res);
      if ((int) res.getOrDefault("unmigratableNoLegacyKey", 0) > 0) {
        log.warn("Část legacy polí nelze přečíst — chybí TAX_ENCRYPTION_KEY v prostředí!");
      }
    } catch (Exception e) {
      // Selhání migrace nesmí shodit aplikaci — data zůstávají čitelná starou cestou
      // (dual-reading); migraci lze dodokončit ručně přes admin endpoint.
      log.error("Migrace legacy dat selhala (aplikace běží dál): {}", e.getMessage(), e);
    }
  }

  /**
   * Samotná migrace — volaná při startu i administrátorem. Vrací statistiky;
   * je idempotentní (lze volat opakovaně).
   */
  @Transactional
  public Map<String, Object> migrateNow() {
    keyRegistry.bootstrap();
    int migratedFields = 0;
    int encryptedIdDocs = 0;
    int unmigratableNoLegacyKey = 0;
    int failed = 0;

    for (SellerTaxProfile p : profiles.findAll()) {
      boolean dirty = false;

      for (FieldRef f : FIELDS) {
        byte[] blob = f.getter().apply(p);
        if (blob == null || blob.length == 0) continue;
        if (envelope.isEnvelope(blob)) continue; // už migrováno → skip (idempotence)
        if (!legacyCrypto.isAvailable()) { unmigratableNoLegacyKey++; continue; }
        try {
          String plain = legacyCrypto.decrypt(blob);
          f.setter().accept(p, envelope.encrypt(plain));
          migratedFields++;
          dirty = true;
        } catch (Exception e) {
          failed++;
          log.warn("Pole '{}' profilu userId={} se starým klíčem nerozluštilo — ponechano.",
              f.name(), p.getUserId());
        }
      }

      // id_doc_bytea: dosud se UKLÁDAL PLAINTEXT (chyba) — nebo je už envelope.
      byte[] doc = p.getIdDoc();
      if (doc != null && doc.length > 0 && !envelope.isEnvelope(doc)) {
        if (looksPlaintext(doc)) {
          // Rozpoznatelný plaintext (PDF/PNG/JPEG/GIF hlavička) → zašifrovat.
          p.setIdDoc(envelope.encryptBytes(doc));
          encryptedIdDocs++;
          dirty = true;
        } else if (legacyCrypto.isAvailable()) {
          try {
            // Binární cesta — nikdy přes String (poškodila by PDF/PNG bajty).
            p.setIdDoc(envelope.encryptBytes(legacyCrypto.decryptBytes(doc)));
            encryptedIdDocs++;
            dirty = true;
          } catch (Exception e) {
            // Nerozluštěný blob NEHÁDÁME na plaintext — poškození by bylo tiché.
            failed++;
            log.warn("Doklad profilu userId={} se nepodařilo migrovat — ponechán beze změny.", p.getUserId());
          }
        } else {
          unmigratableNoLegacyKey++;
        }
      }

      if (dirty) {
        p.setUpdatedAt(OffsetDateTime.now());
        profiles.save(p);
      }
    }

    Map<String, Object> res = new LinkedHashMap<>();
    res.put("migratedFields", migratedFields);
    res.put("encryptedIdDocs", encryptedIdDocs);
    res.put("unmigratableNoLegacyKey", unmigratableNoLegacyKey);
    res.put("failed", failed);
    return res;
  }

  /** Je blob rozpoznatelně plaintext doklad (PDF/PNG/JPEG/GIF hlavička)? */
  public static boolean looksPlaintext(byte[] doc) {
    if (doc == null || doc.length < 4) return false;
    if (doc[0] == '%' && doc[1] == 'P' && doc[2] == 'D' && doc[3] == 'F') return true;
    if (doc[0] == (byte) 0x89 && doc[1] == 'P' && doc[2] == 'N' && doc[3] == 'G') return true;
    if (doc[0] == (byte) 0xFF && doc[1] == (byte) 0xD8 && doc[2] == (byte) 0xFF) return true;
    return doc[0] == 'G' && doc[1] == 'I' && doc[2] == 'F' && doc[3] == '8';
  }

  /** Stav pro admin: kolik polí zbývá v legacy formátu (cíl je 0). */
  @Transactional(readOnly = true)
  public Map<String, Object> status() {
    long legacyFields = 0;
    long profilesChecked = 0;
    for (SellerTaxProfile p : profiles.findAll()) {
      profilesChecked++;
      for (FieldRef f : FIELDS) {
        byte[] blob = f.getter().apply(p);
        if (blob != null && blob.length > 0 && !envelope.isEnvelope(blob)) legacyFields++;
      }
      byte[] doc = p.getIdDoc();
      if (doc != null && doc.length > 0 && !envelope.isEnvelope(doc)) legacyFields++;
    }
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("legacyFieldsRemaining", legacyFields);
    m.put("profilesChecked", profilesChecked);
    m.put("legacyKeyAvailable", legacyCrypto.isAvailable());
    return m;
  }
}