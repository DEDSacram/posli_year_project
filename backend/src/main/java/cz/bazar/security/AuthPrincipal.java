package cz.bazar.security;

import java.security.Principal;
import java.util.Set;

/**
 * Ověřený obsah access tokenu. Vzniká výhradně ve {@link JwtFilter} po ověření
 * podpisu, expirace a revokačních klíčů v Redisu; do DB se při ověření nesahá.
 */
public record AuthPrincipal(long userId, String sid, long ver, Set<String> roles) implements Principal {
  public boolean hasRole(String role) { return roles != null && roles.contains(role); }
  public boolean hasAnyRole(String... roles) {
    if (this.roles == null) return false;
    for (String r : roles) if (this.roles.contains(r)) return true;
    return false;
  }
  @Override
  public String getName() {
    return Long.toString(userId);
  }
}
