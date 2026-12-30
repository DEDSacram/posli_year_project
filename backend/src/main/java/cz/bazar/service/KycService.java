package cz.bazar.service;

import cz.bazar.crypto.envelope.EnvelopeCryptoService;
import cz.bazar.crypto.envelope.KeyRegistryService;
import cz.bazar.domain.KycDocument;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.KycDocumentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;

/**
 * KYC dokumenty jsou šifrované v samostatné tabulce (envelope AES-256-GCM),
 * odděleně od živého daňového profilu. Při archivaci se obsah přešifruje
 * DAC7 cohort klíčem a po uplynutí retence se smaže i s klíčem.
 */
@Service
@RequiredArgsConstructor
public class KycService {
  private final KycDocumentRepository repo;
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
    for (KycDocument old : repo.findByUserIdAndStatus(userId, KycDocument.STATUS_LIVE)) {
      old.setStatus(KycDocument.STATUS_DELETED);
      old.setContentEnc(null);
      old.setDeletedAt(OffsetDateTime.now());
      repo.save(old);
    }
    KycDocument doc = new KycDocument();
    doc.setUserId(userId);
    doc.setContentEnc(blob);
    doc.setSha256(sha256(raw));
    doc.setMime(mime == null ? "application/octet-stream" : mime);
    doc.setSizeBytes(raw.length);
    doc.setKeyId(EnvelopeCryptoService.keyIdOf(blob));
    doc.setStatus(KycDocument.STATUS_LIVE);
    doc.setCreatedAt(OffsetDateTime.now());
    return repo.save(doc);
  }

  public byte[] readDecrypted(KycDocument doc) {
    if (doc.getContentEnc() == null || doc.getContentEnc().length == 0) {
      throw new IllegalStateException("KYC dokument nemá šifrovaný obsah.");
    }
    return crypto.decryptBytes(doc.getContentEnc());
  }

  /** Přesune živý KYC dokument do DAC7 archivu pod cohort klíč daného roku. */
  @Transactional
  public void archiveLiveForUser(Long userId, int cohortYear, OffsetDateTime retentionUntil) {
    KeyRegistryService.ActiveKey archiveKey = keys.getOrCreateArchiveKey(cohortYear);
    for (KycDocument doc : repo.findByUserIdAndStatusOrderByIdDesc(userId, KycDocument.STATUS_LIVE)) {
      byte[] raw = readDecrypted(doc);
      byte[] blob = crypto.encryptWithKey(archiveKey, raw);
      doc.setContentEnc(blob);
      doc.setKeyId(archiveKey.id());
      doc.setStatus(KycDocument.STATUS_ARCHIVED);
      doc.setArchivedAt(OffsetDateTime.now());
      doc.setRetentionUntil(retentionUntil);
      repo.save(doc);
    }
  }

  /** Smaže všechny KYC dokumenty uživatele (bez DAC7 holdu). */
  @Transactional
  public void purgeForUser(Long userId) {
    for (KycDocument doc : repo.findByUserId(userId)) {
      if (!KycDocument.STATUS_DELETED.equals(doc.getStatus())) {
        doc.setStatus(KycDocument.STATUS_DELETED);
        doc.setContentEnc(null);
        doc.setDeletedAt(OffsetDateTime.now());
        repo.save(doc);
      }
    }
  }

  /** Smaže archivované KYC dokumenty po uplynutí retence; vrací počet. */
  @Transactional
  public int purgeExpiredArchived(OffsetDateTime now) {
    List<KycDocument> expired = repo.findByStatusAndRetentionUntilBefore(KycDocument.STATUS_ARCHIVED, now);
    for (KycDocument doc : expired) {
      doc.setStatus(KycDocument.STATUS_DELETED);
      doc.setContentEnc(null);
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
