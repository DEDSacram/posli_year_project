package cz.bazar.service;

import cz.bazar.crypto.envelope.EnvelopeCryptoService;
import cz.bazar.crypto.envelope.KeyRegistryService;
import cz.bazar.domain.KycDocument;
import cz.bazar.exception.ApiException;
import cz.bazar.integration.ObjectStorageService;
import cz.bazar.repository.KycDocumentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;

/**
 * KYC dokumenty jsou mimo databázi: v objektovém úložišti leží jen ciphertext
 * (envelope AES-256-GCM), metadata a klíč jsou v DB. Při archivaci se objekt
 * přešifruje DAC7 cohort klíčem a po uplynutí retence se smaže i s klíčem.
 */
@Service
@RequiredArgsConstructor
public class KycService {
  private final KycDocumentRepository repo;
  private final ObjectStorageService storage;
  private final EnvelopeCryptoService crypto;
  private final KeyRegistryService keys;

  public boolean hasLive(Long userId) {
    return repo.existsByUserIdAndStatus(userId, KycDocument.STATUS_LIVE);
  }

  public KycDocument findLive(Long userId) {
    var list = repo.findByUserIdAndStatusOrderByIdDesc(userId, KycDocument.STATUS_LIVE);
    return list.isEmpty() ? null : list.get(0);
  }

  @Transactional
  public KycDocument uploadLive(Long userId, byte[] raw, String mime) {
    byte[] blob = crypto.encryptBytes(raw);
    String objectKey = "kyc/live/" + userId + "/" + UUID.randomUUID();
    storage.put(objectKey, blob, "application/octet-stream");
    try {
      for (KycDocument old : repo.findByUserIdAndStatus(userId, KycDocument.STATUS_LIVE)) {
        old.setStatus(KycDocument.STATUS_DELETED);
        old.setDeletedAt(OffsetDateTime.now());
        repo.save(old);
        try { storage.delete(old.getObjectKey()); } catch (RuntimeException ignored) { /* orphan cleanup later */ }
      }
      KycDocument doc = new KycDocument();
      doc.setUserId(userId);
      doc.setObjectKey(objectKey);
      doc.setSha256(sha256(raw));
      doc.setMime(mime == null ? "application/octet-stream" : mime);
      doc.setSizeBytes(raw.length);
      doc.setKeyId(EnvelopeCryptoService.keyIdOf(blob));
      doc.setStatus(KycDocument.STATUS_LIVE);
      doc.setCreatedAt(OffsetDateTime.now());
      return repo.save(doc);
    } catch (RuntimeException e) {
      try { storage.delete(objectKey); } catch (RuntimeException ignored) { /* best effort */ }
      throw e;
    }
  }

  public byte[] readDecrypted(KycDocument doc) {
    byte[] blob = storage.get(doc.getObjectKey());
    return crypto.decryptBytes(blob);
  }

  /** Přesune živý KYC dokument do DAC7 archivu pod cohort klíč daného roku. */
  @Transactional
  public void archiveLiveForUser(Long userId, int cohortYear, OffsetDateTime retentionUntil) {
    KeyRegistryService.ActiveKey archiveKey = keys.getOrCreateArchiveKey(cohortYear);
    for (KycDocument doc : repo.findByUserIdAndStatusOrderByIdDesc(userId, KycDocument.STATUS_LIVE)) {
      byte[] raw = readDecrypted(doc);
      byte[] blob = crypto.encryptWithKey(archiveKey, raw);
      String newKey = "kyc/archive/" + cohortYear + "/" + UUID.randomUUID();
      storage.put(newKey, blob, "application/octet-stream");
      String oldKey = doc.getObjectKey();
      doc.setObjectKey(newKey);
      doc.setKeyId(archiveKey.id());
      doc.setStatus(KycDocument.STATUS_ARCHIVED);
      doc.setArchivedAt(OffsetDateTime.now());
      doc.setRetentionUntil(retentionUntil);
      repo.save(doc);
      if (!oldKey.equals(newKey)) {
        try { storage.delete(oldKey); } catch (RuntimeException ignored) { /* orphan cleanup later */ }
      }
    }
  }

  /** Smaže všechny živé KYC dokumenty uživatele (bez DAC7 hold). */
  @Transactional
  public void purgeForUser(Long userId) {
    for (KycDocument doc : repo.findByUserId(userId)) {
      if (!KycDocument.STATUS_DELETED.equals(doc.getStatus())) {
        try { storage.delete(doc.getObjectKey()); } catch (RuntimeException ignored) { /* DB metadata still deleted */ }
      }
      doc.setStatus(KycDocument.STATUS_DELETED);
      doc.setDeletedAt(OffsetDateTime.now());
      repo.save(doc);
    }
  }

  /** Smaže archivované KYC dokumenty po uplynutí retence; vrací počet. */
  @Transactional
  public int purgeExpiredArchived(OffsetDateTime now) {
    List<KycDocument> expired = repo.findByStatusAndRetentionUntilBefore(KycDocument.STATUS_ARCHIVED, now);
    for (KycDocument doc : expired) {
      try { storage.delete(doc.getObjectKey()); } catch (RuntimeException ignored) { /* metadata cleanup continues */ }
      doc.setStatus(KycDocument.STATUS_DELETED);
      doc.setDeletedAt(now);
      repo.save(doc);
    }
    return expired.size();
  }

  public KycDocument requireForAdmin(Long userId) {
    KycDocument doc = findLive(userId);
    if (doc == null) throw ApiException.unprocessable("NO_DOCUMENT", "Obchodník nemá nahrán žádný doklad.");
    return doc;
  }

  public static String sha256(byte[] data) {
    try {
      return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
    } catch (Exception e) {
      throw new IllegalStateException("SHA-256 nedostupný", e);
    }
  }
}
