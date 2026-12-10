package cz.bazar.security;

import cz.bazar.domain.User;
import cz.bazar.repository.UserRepository;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

/**
 * Ověří access token a — autoritativně podle databáze — nastaví oprávnění.
 * Claim `admin` z tokenu se záměrně nepoužívá: po odebrání role nebo blokaci
 * účtu musí změna platit okamžitě, ne až po expiraci tokenu.
 */
@Component
@RequiredArgsConstructor
public class JwtFilter extends OncePerRequestFilter {
  private final JwtService jwt;
  private final UserRepository users;

  @Override
  protected void doFilterInternal(HttpServletRequest req, HttpServletResponse res, FilterChain chain)
          throws ServletException, IOException {
    String h = req.getHeader("Authorization");
    if (h != null && h.startsWith("Bearer ")) {
      try {
        var claims = jwt.parse(h.substring(7));
        if ("access".equals(claims.get("typ", String.class))) {
          String email = claims.get("email", String.class);
          var found = email == null ? java.util.Optional.<User>empty()
              : users.findByEmailIgnoreCase(email);
          if (found.isEmpty()) {
            SecurityContextHolder.clearContext();
          } else {
            User u = found.get();
            if (u.isBlocked()) {
              writeError(res, 403, "ACCOUNT_BLOCKED", "Účet byl zablokován administrátorem.");
              return;
            }
            if (u.getDeletedAt() != null) {
              writeError(res, 401, "ACCOUNT_DELETED", "Účet byl smazán.");
              return;
            }
            List<SimpleGrantedAuthority> auth = new ArrayList<>();
            auth.add(new SimpleGrantedAuthority("ROLE_USER"));
            if (u.isAdmin()) auth.add(new SimpleGrantedAuthority("ROLE_ADMIN"));
            var authentication = new UsernamePasswordAuthenticationToken(u.getEmail(), null, auth);
            authentication.setDetails(claims.getSubject());
            SecurityContextHolder.getContext().setAuthentication(authentication);
          }
        }
      } catch (Exception ignored) {
        SecurityContextHolder.clearContext();
      }
    }
    chain.doFilter(req, res);
  }

  private void writeError(HttpServletResponse res, int status, String code, String messageCs)
          throws IOException {
    res.setStatus(status);
    res.setContentType("application/json;charset=UTF-8");
    String esc = messageCs.replace("\\", "\\\\").replace("\"", "\\\"");
    res.getWriter().write("{\"code\":\"" + code + "\",\"messageCs\":\"" + esc + "\"}");
  }
}
