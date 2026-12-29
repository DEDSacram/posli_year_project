package cz.bazar.service;

import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.AuthPrincipal;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class CurrentUserService {
  private final UserRepository users;

  private AuthPrincipal principalOrNull() {
    Authentication a = SecurityContextHolder.getContext().getAuthentication();
    if (a == null || !(a.getPrincipal() instanceof AuthPrincipal p)) return null;
    return p;
  }

  /** ID přihlášeného uživatele z ověřeného access tokenu — bez přístupu do DB. */
  public Long requireId() {
    AuthPrincipal p = principalOrNull();
    if (p == null) throw ApiException.unauthorized("UNAUTHORIZED", "Nejste přihlášeni.");
    return p.userId();
  }

  /**
   * Načte aktuální entitu uživatele pro obchodní logiku, která potřebuje její data
   * (e-mail, profil, hash hesla, vazby). Ověření tokenu už proběhlo ve filtru.
   */
  public User require() {
    Long id = requireId();
    User u = users.findById(id)
        .orElseThrow(() -> ApiException.unauthorized("UNAUTHORIZED", "Uživatel neexistuje."));
    // Obranná pojistka vedle Redisu; entitu už máme načtenou, dotaz navíc to nestojí.
    if (u.getDeletedAt() != null) {
      throw ApiException.unauthorized("ACCOUNT_DELETED", "Účet byl smazán.");
    }
    if (u.isBlocked()) {
      throw ApiException.forbidden("ACCOUNT_BLOCKED", "Účet byl zablokován administrátorem.");
    }
    return u;
  }

  /** ID přihlášeného uživatele, nebo null pro hosta — bez výjimky a bez DB. */
  public Long currentUserId() {
    AuthPrincipal p = principalOrNull();
    return p == null ? null : p.userId();
  }

  public Long optionalId() {
    return currentUserId();
  }
}
