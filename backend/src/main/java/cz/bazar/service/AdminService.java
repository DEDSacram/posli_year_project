package cz.bazar.service;

import cz.bazar.domain.AuditLog;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.AuditLogRepository;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.TokenRevocationStore;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Správa systému administrátorem: čtení auditní stopy, výpis uživatelů
 * a blokace účtů. Každý zásah je zapsán do audit logu.
 */
@Service
@RequiredArgsConstructor
public class AdminService {
  private static final int MAX_LIMIT = 50;

  private final AuditLogRepository auditLogRepo;
  private final UserRepository users;
  private final CurrentUserService current;
  private final AuditService audit;
  private final RefreshTokenTxOps refreshTxOps;
  private final TokenRevocationStore revocations;
  private final EmailCryptoService emails;

  /**
   * Audit log — stránkovaný, volitelně filtrovaný podle akce.
   * Čtení je samo o sobě citlivé, proto se také zaloguje — transakce proto musí být
   * zapisovací (na read-only transakci PostgreSQL INSERT odmítne).
   */
  @Transactional
  public Map<String, Object> auditTrail(String action, Long cursor, int limit) {
    User admin = current.require();
    int n = Math.min(Math.max(limit, 1), MAX_LIMIT);
    String filter = action == null || action.isBlank() ? null : action.strip();
    List<AuditLog> rows;
    if (filter != null) {
      rows = cursor == null
          ? auditLogRepo.findByActionOrderByIdDesc(filter, PageRequest.of(0, n + 1))
          : auditLogRepo.findByActionAndIdLessThanOrderByIdDesc(filter, cursor, PageRequest.of(0, n + 1));
    } else {
      rows = cursor == null
          ? auditLogRepo.findByOrderByIdDesc(PageRequest.of(0, n + 1))
          : auditLogRepo.findByIdLessThanOrderByIdDesc(cursor, PageRequest.of(0, n + 1));
    }
    String next = null;
    List<AuditLog> page = rows;
    if (rows.size() > n) {
      page = rows.subList(0, n);
      next = String.valueOf(page.get(page.size() - 1).getId());
    }
    audit.log(admin.getId(), "AUDIT_TRAIL_READ", "audit", null);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", page.stream().map(this::toMap).toList());
    out.put("nextCursor", next);
    return out;
  }

  /** Výpis uživatelů pro administraci, volitelně s fulltextovým filtrem. */
  @Transactional
  public Map<String, Object> users(String q, Long cursor, int limit) {
    User admin = current.require();
    int n = Math.min(Math.max(limit, 1), MAX_LIMIT);
    String query = q == null ? "" : q.strip();
    List<User> rows;
    if (query.contains("@")) {
      List<User> matches = users.findByEmailBidxIn(emails.blindCandidates(query)).stream()
          .filter(u -> cursor == null || u.getId() < cursor)
          .sorted((a, b) -> Long.compare(b.getId(), a.getId()))
          .limit(n + 1L)
          .toList();
      rows = matches;
    } else {
      rows = cursor == null
          ? users.searchFirst(query, PageRequest.of(0, n + 1))
          : users.search(query, cursor, PageRequest.of(0, n + 1));
    }
    String next = null;
    List<User> page = rows;
    if (rows.size() > n) {
      page = rows.subList(0, n);
      next = String.valueOf(page.get(page.size() - 1).getId());
    }
    audit.log(admin.getId(), "ADMIN_USERS_READ", "user", null, "USER_ADMINISTRATION",
        "email(masked),displayName,roles");
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", page.stream().map(this::toUserMap).toList());
    out.put("nextCursor", next);
    out.put("readBy", admin.getId());
    return out;
  }

  /** Blokace účtu — odlišná od GDPR soft-delete, data se nemění. */
  @Transactional
  public Map<String, Object> block(Long userId, String reason) {
    User admin = current.require();
    User target = users.findByIdForUpdate(userId)
        .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "Uživatel nenalezen."));
    if (target.isAdmin())
      throw ApiException.forbidden("CANNOT_BLOCK_ADMIN", "Administrátora nelze zablokovat.");
    if (target.getId().equals(admin.getId()))
      throw ApiException.forbidden("CANNOT_BLOCK_SELF", "Nelze zablokovat vlastní účet.");
    target.setBlockedAt(OffsetDateTime.now());
    target.setBlockReason(reason);
    users.save(target);
    // Odvolání refresh session a zápis revokačního klíče před commitem: po úspěšné
    // blokaci nesmí existovat token, který by ještě prošel.
    refreshTxOps.revokeAllForUserInTx(target);
    revocations.revokeUser(userId, TokenRevocationStore.REASON_BLOCKED);
    audit.log(admin.getId(), "USER_BLOCKED", "user", userId);
    return toUserMap(target);
  }

  @Transactional
  public Map<String, Object> unblock(Long userId) {
    User admin = current.require();
    User target = users.findByIdForUpdate(userId)
        .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "Uživatel nenalezen."));
    target.setBlockedAt(null);
    target.setBlockReason(null);
    users.save(target);
    audit.log(admin.getId(), "USER_UNBLOCKED", "user", userId);
    // Až po commitu; když by DB zápis spadl, uživatel nesmí zůstat odblokovaný jen v Redisu.
    TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
      @Override
      public void afterCommit() {
        revocations.unrevokeUser(userId);
      }
    });
    return toUserMap(target);
  }

  /** Změna rolí uživatele (jen ADMIN); okamžitě zneplatní jeho session. */
  @Transactional
  public Map<String, Object> setRoles(Long userId, java.util.Set<String> newRoles) {
    User admin = current.require();
    java.util.Set<String> allowed = java.util.Set.of("SUPPORT", "COMPLIANCE", "FINANCE", "ADMIN");
    java.util.Set<String> roles = new java.util.HashSet<>();
    if (newRoles != null) for (String r : newRoles) {
      if (!allowed.contains(r)) throw ApiException.badRequest("INVALID_ROLE", "Neznámá role: " + r);
      roles.add(r);
    }
    User target = users.findByIdForUpdate(userId)
        .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "Uživatel nenalezen."));
    if (target.getId().equals(admin.getId()) && !roles.contains("ADMIN")) {
      throw ApiException.badRequest("CANNOT_DEMOTE_SELF", "Nemůžete odebrat ADMIN sám sobě.");
    }
    if (!roles.contains("ADMIN") && anotherAdmins(users, target) == 0) {
      throw ApiException.badRequest("LAST_ADMIN", "Nelze odebrat poslední ADMIN roli.");
    }
    long nextVersion = target.getAuthVersion() + 1;
    target.setRoles(roles);
    target.setAuthVersion(nextVersion);
    users.save(target);
    refreshTxOps.revokeAllForUserInTx(target);
    revocations.setAuthVersion(target.getId(), nextVersion);
    audit.log(admin.getId(), "USER_ROLES_UPDATED", "user", target.getId(), "ACCESS_CONTROL",
        "roles=" + String.join(",", roles));
    return toUserMap(target);
  }

  private static long anotherAdmins(cz.bazar.repository.UserRepository users, User target) {
    return users.findAll().stream()
        .filter(u -> !u.getId().equals(target.getId()) && u.getDeletedAt() == null && u.hasRole("ADMIN"))
        .count();
  }

  private Map<String, Object> toMap(AuditLog a) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", a.getId());
    m.put("actorId", a.getActorId());
    m.put("actorRole", a.getActorRole());
    m.put("action", a.getAction());
    m.put("targetType", a.getTargetType());
    m.put("targetId", a.getTargetId());
    m.put("purpose", a.getPurpose());
    m.put("fields", a.getFields());
    m.put("createdAt", a.getCreatedAt());
    return m;
  }

  private Map<String, Object> toUserMap(User u) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", u.getId());
    String decrypted = u.getEmailEnc() == null ? null : emails.decrypt(u);
    m.put("email", maskEmail(decrypted));
    m.put("displayName", u.getDisplayName());
    m.put("sellerType", u.getSellerType());
    m.put("isAdmin", u.hasRole("ADMIN"));
    m.put("roles", new java.util.TreeSet<>(u.getRoles()));
    m.put("blocked", u.isBlocked());
    m.put("blockReason", u.getBlockReason());
    m.put("deleted", u.getDeletedAt() != null);
    m.put("processingRestricted", u.getProcessingRestrictedAt() != null);
    m.put("createdAt", u.getCreatedAt());
    return m;
  }

  static String maskEmail(String email) {
    if (email == null || email.isBlank()) return null;
    int at = email.indexOf('@');
    if (at <= 0) return "***";
    return email.charAt(0) + "***@" + email.substring(at + 1);
  }
}