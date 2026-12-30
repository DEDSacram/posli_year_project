package cz.bazar.service;

import cz.bazar.domain.AuditLog;
import cz.bazar.repository.AuditLogRepository;
import cz.bazar.security.AuthPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;

@Service
@RequiredArgsConstructor
public class AuditService {
  private final AuditLogRepository repo;

  public void log(Long actorId, String action, String targetType, Long targetId) {
    log(actorId, action, targetType, targetId, null, null);
  }

  public void log(Long actorId, String action, String targetType, Long targetId,
                  String purpose, String fields) {
    AuditLog a = new AuditLog();
    a.setActorId(actorId);
    a.setAction(action);
    a.setTargetType(targetType);
    a.setTargetId(targetId);
    a.setActorRole(currentActorRole());
    a.setPurpose(purpose);
    a.setFields(fields);
    a.setRequestId(java.util.UUID.randomUUID().toString());
    a.setCreatedAt(OffsetDateTime.now());
    repo.save(a);
  }

  /** Role aktéra z ověřeného SecurityContextu (nebo SYSTEM pro schedulery). */
  public String currentActorRole() {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth != null && auth.getPrincipal() instanceof AuthPrincipal p) {
      if (p.roles() == null || p.roles().isEmpty()) return "USER";
      return String.join(",", p.roles().stream().sorted().toList());
    }
    return "SYSTEM";
  }

  public boolean currentActorHasRole(String role) {
    Authentication auth = SecurityContextHolder.getContext().getAuthentication();
    return auth != null && auth.getPrincipal() instanceof AuthPrincipal p && p.hasRole(role);
  }
}
