package cz.bazar.security;

import cz.bazar.security.TokenRevocationStore.AccessCheck;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Ověří access token lokálně (podpis + expirace) a proti krátkodobým
 * revokačním klíčům v Redisu. SQL databázi při ověřování tokenu vůbec nepoužívá.
 * Role se berou z podepsaného claimu; jejich změny nejsou v systému dynamické.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class JwtFilter extends OncePerRequestFilter {
  private final JwtService jwt;
  private final TokenRevocationStore revocations;

  @Override
  protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
          throws ServletException, IOException {
    String header = req.getHeader("Authorization");
    if (header != null && header.startsWith("Bearer ")) {
      AuthPrincipal principal = parsePrincipal(header.substring(7));
      if (principal != null) {
        AccessCheck check;
        try {
          check = revocations.checkAccess(principal.userId(), principal.sid(), principal.ver());
        } catch (RuntimeException e) {
          log.error("Revokační kontrola access tokenu selhala", e);
          writeError(res, 503, "AUTH_UNAVAILABLE", "Ověření přihlášení je dočasně nedostupné.");
          return;
        }
        switch (check) {
          case BLOCKED -> {
            writeError(res, 403, "ACCOUNT_BLOCKED", "Účet byl zablokován administrátorem.");
            return;
          }
          case DELETED -> {
            writeError(res, 401, "ACCOUNT_DELETED", "Účet byl smazán.");
            return;
          }
          case SESSION_REVOKED -> {
            writeError(res, 401, "SESSION_REVOKED", "Relace byla odhlášena.");
            return;
          }
          case VERSION_MISMATCH -> {
            writeError(res, 401, "TOKEN_REVOKED", "Přihlašovací údaje byly změněny, přihlaste se znovu.");
            return;
          }
          case OK -> authenticate(principal);
        }
      }
    }
    chain.doFilter(req, res);
  }

  private AuthPrincipal parsePrincipal(String raw) {
    try {
      Claims claims = jwt.parse(raw);
      if (!JwtService.TYPE_ACCESS.equals(claims.get(JwtService.CLAIM_TYPE, String.class))) return null;
      String subject = claims.getSubject();
      String sid = claims.get(JwtService.CLAIM_SID, String.class);
      Long ver = JwtService.longClaim(claims, JwtService.CLAIM_VERSION);
      Object rawRoles = claims.get(JwtService.CLAIM_ROLES);
      if (subject == null || sid == null || sid.isBlank() || ver == null || !(rawRoles instanceof java.util.Collection<?> rc)) return null;
      java.util.Set<String> roles = new java.util.HashSet<>();
      for (Object o : rc) if (o instanceof String rs && !rs.isBlank()) roles.add(rs);
      return new AuthPrincipal(Long.parseLong(subject), sid, ver, java.util.Set.copyOf(roles));
    } catch (Exception e) {
      SecurityContextHolder.clearContext();
      return null;
    }
  }

  private void authenticate(AuthPrincipal principal) {
    List<SimpleGrantedAuthority> authorities = new ArrayList<>();
    authorities.add(new SimpleGrantedAuthority("ROLE_USER"));
    for (String role : principal.roles()) {
      authorities.add(new SimpleGrantedAuthority("ROLE_" + role));
    }
    SecurityContextHolder.getContext().setAuthentication(
        new UsernamePasswordAuthenticationToken(principal, null, authorities));
  }

  private void writeError(HttpServletResponse res, int status, String code, String messageCs)
          throws IOException {
    res.setStatus(status);
    res.setContentType("application/json;charset=UTF-8");
    String esc = messageCs.replace("\\", "\\\\").replace("\"", "\\\"");
    res.getWriter().write("{\"code\":\"" + code + "\",\"messageCs\":\"" + esc + "\"}");
  }
}
