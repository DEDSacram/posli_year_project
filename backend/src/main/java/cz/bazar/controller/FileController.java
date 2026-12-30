package cz.bazar.controller;

import cz.bazar.domain.KycDocument;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.KycDocumentRepository;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.SignedUrlService;
import cz.bazar.service.AuditService;
import cz.bazar.service.KycService;
import cz.bazar.service.SellerService;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Stažení KYC dokumentu přes krátkodobě podepsané URL (bez Bearer tokenu v URL). */
@RestController
public class FileController {
  private final SignedUrlService signed;
  private final KycDocumentRepository docs;
  private final KycService kyc;
  private final UserRepository users;
  private final AuditService audit;

  public FileController(SignedUrlService signed, KycDocumentRepository docs, KycService kyc,
                        UserRepository users, AuditService audit) {
    this.signed = signed;
    this.docs = docs;
    this.kyc = kyc;
    this.users = users;
    this.audit = audit;
  }

  @GetMapping("/files/kyc")
  public ResponseEntity<byte[]> kyc(@RequestParam("token") String token) {
    SignedUrlService.Claims claims = signed.verify(token);
    User actor = users.findById(claims.actorId())
        .orElseThrow(() -> ApiException.unauthorized("UNAUTHORIZED", "Neplatný odkaz."));
    if (actor.getDeletedAt() != null || actor.isBlocked() || !actor.hasRole("COMPLIANCE")) {
      throw ApiException.forbidden("FORBIDDEN", "Nemáte oprávnění k této akci.");
    }
    KycDocument doc = docs.findById(claims.documentId())
        .orElseThrow(() -> ApiException.notFound("DOCUMENT_NOT_FOUND", "Doklad nenalezen."));
    if (KycDocument.STATUS_DELETED.equals(doc.getStatus())) {
      throw ApiException.notFound("DOCUMENT_NOT_FOUND", "Doklad nenalezen.");
    }
    byte[] raw = kyc.readDecrypted(doc);
    String mime = SellerService.sniffDocumentMime(raw);
    MediaType type = mime == null ? MediaType.APPLICATION_OCTET_STREAM : MediaType.parseMediaType(mime);
    audit.log(actor.getId(), "KYC_DOCUMENT_DOWNLOADED", "user", doc.getUserId(),
        "KYC_VERIFICATION", "kyc_document");
    return ResponseEntity.ok()
        .contentType(type)
        .cacheControl(CacheControl.noStore())
        .header("Content-Disposition", "inline; filename=\"doklad\"")
        .body(raw);
  }
}
