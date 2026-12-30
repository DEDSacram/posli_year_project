package cz.bazar.service;

import cz.bazar.crypto.BlindIndexService;
import cz.bazar.crypto.envelope.EnvelopeCryptoService;
import cz.bazar.crypto.envelope.KeyRegistryService;
import cz.bazar.domain.KycDocument;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Idempotentní migrace při startu:
 *  1) plaintext e-maily → šifrovaný sloupec + HMAC blind index,
 *  2) reindex blind indexu po rotaci klíče,
 *  3) legacy KYC id_doc_bytea → šifrované objektové úložiště,
 *  4) doplnění DAC7 archivu pro existující dokončené prodeje.
 * Po úspěšné migraci jsou legacy sloupce vyčištěné na NULL.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DataMigrationRunner implements ApplicationRunner {
  private final JdbcTemplate jdbc;
  private final EmailCryptoService emails;
  private final BlindIndexService blind;
  private final EnvelopeCryptoService crypto;
  private final KeyRegistryService keys;
  private final KycService kyc;
  private final Dac7ArchiveService archive;

  @Override
  public void run(ApplicationArguments args) {
    keys.bootstrap();
    int migratedEmails = migrateLegacyEmails();
    int reindexed = reindexBlindIndex();
    int migratedKyc = migrateLegacyKyc();
    int archived = archive.backfill();
    if (migratedEmails + reindexed + migratedKyc + archived > 0) {
      log.info("Data migration: emails={} blindReindex={} kyc={} dac7Sales={}",
          migratedEmails, reindexed, migratedKyc, archived);
    }
  }

  private int migrateLegacyEmails() {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "select id, email from users where email is not null and email_enc is null");
    int n = 0;
    for (Map<String, Object> row : rows) {
      long id = ((Number) row.get("id")).longValue();
      Object rawObj = row.get("email");
      String raw = rawObj == null ? null : rawObj.toString();
      if (raw == null) continue;
      var encrypted = emails.encrypt(raw);
      jdbc.update("""
          update users set email_enc = ?, email_bidx = ?, email_bidx_key_version = ?,
                          email = null
          where id = ?
          """, encrypted.encrypted(), encrypted.blindIndex(), encrypted.keyVersion(), id);
      n++;
    }
    // případné zbytky legacy plaintextu už nikdy nenecháme v DB
    jdbc.update("update users set email = null where email is not null");
    return n;
  }

  private int reindexBlindIndex() {
    List<Map<String, Object>> rows = jdbc.queryForList("""
        select id, email_enc, email_bidx, email_bidx_key_version from users
        where email_enc is not null
          and (email_bidx is null or email_bidx_key_version is null
               or email_bidx_key_version <> ?)
        """, blind.activeVersion());
    int n = 0;
    for (Map<String, Object> row : rows) {
      long id = ((Number) row.get("id")).longValue();
      String raw = crypto.decrypt((byte[]) row.get("email_enc"));
      byte[] bidx = blind.activeHmac(raw);
      jdbc.update("""
          update users set email_bidx = ?, email_bidx_key_version = ? where id = ?
          """, bidx, blind.activeVersion(), id);
      n++;
    }
    return n;
  }

  private int migrateLegacyKyc() {
    List<Map<String, Object>> rows = jdbc.queryForList(
        "select user_id, id_doc_bytea from seller_tax_profile where id_doc_bytea is not null");
    int n = 0;
    for (Map<String, Object> row : rows) {
      long userId = ((Number) row.get("user_id")).longValue();
      byte[] legacy = (byte[]) row.get("id_doc_bytea");
      try {
        if (!kyc.hasLive(userId) && legacy != null && legacy.length > 0) {
          byte[] raw = crypto.decryptBytes(legacy);
          String mime = SellerService.sniffDocumentMime(raw);
          kyc.uploadLive(userId, raw, mime == null ? "application/octet-stream" : mime);
          n++;
        }
        jdbc.update("update seller_tax_profile set id_doc_bytea = null where user_id = ?", userId);
      } catch (RuntimeException e) {
        // Nikdy netichnout: nečitelný legacy doklad by byl ztracený; start raději selže.
        throw new IllegalStateException("Migrace KYC dokumentu uživatele " + userId + " selhala.", e);
      }
    }
    return n;
  }
}
