package cz.bazar.security;

import java.security.Principal;

/**
 * Ověřený obsah access tokenu. Vzniká výhradně ve {@link JwtFilter} po ověření
 * podpisu, expirace a revokačních klíčů v Redisu; do DB se při ověření nesahá.
 */
public record AuthPrincipal(long userId, String sid, long ver, boolean admin) implements Principal {
  @Override
  public String getName() {
    return Long.toString(userId);
  }
}
