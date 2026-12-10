package cz.bazar.service;

import lombok.RequiredArgsConstructor;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Service;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.UserRepository;

@Service
@RequiredArgsConstructor
public class CurrentUserService {
  private final UserRepository users;

  public User require() {
    Authentication a = SecurityContextHolder.getContext().getAuthentication();
    if (a == null || a.getName() == null || "anonymousUser".equals(a.getName())) {
      throw ApiException.unauthorized("UNAUTHORIZED", "Nejste přihlášeni.");
    }
    User u = users.findByEmailIgnoreCase(a.getName())
        .orElseThrow(() -> ApiException.unauthorized("UNAUTHORIZED", "Uživatel neexistuje."));
    // Pojistka vedle JwtFilter: zablokovaný/smazaný účet nesmí pracovat ani
    // s tokenem vydaným před blokací.
    if (u.getDeletedAt() != null) {
      throw ApiException.unauthorized("ACCOUNT_DELETED", "Účet byl smazán.");
    }
    if (u.isBlocked()) {
      throw ApiException.forbidden("ACCOUNT_BLOCKED", "Účet byl zablokován administrátorem.");
    }
    return u;
  }

  /** ID přihlášeného uživatele, nebo null pro hosta — bez výjimky (pro veřejné výpisy). */
  public Long currentUserId() {
    Authentication a = SecurityContextHolder.getContext().getAuthentication();
    if (a == null || a.getName() == null || "anonymousUser".equals(a.getName())) return null;
    return users.findByEmailIgnoreCase(a.getName()).map(User::getId).orElse(null);
  }
  public Long optionalId() {
    try {
      return require().getId();
    } catch (ApiException e) {
      return null;
    }
  }
}
