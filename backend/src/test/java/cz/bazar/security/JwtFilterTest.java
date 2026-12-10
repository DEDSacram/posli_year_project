package cz.bazar.security;

import cz.bazar.domain.User;
import cz.bazar.repository.UserRepository;
import io.jsonwebtoken.Claims;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.OffsetDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Filtr bere oprávnění z databáze, ne z (potenciálně zastaralého) claimu v tokenu. */
class JwtFilterTest {

  private JwtService jwt;
  private UserRepository users;
  private JwtFilter filter;
  private FilterChain chain;
  private MockHttpServletRequest req;
  private MockHttpServletResponse res;

  @BeforeEach
  void setUp() {
    jwt = mock(JwtService.class);
    users = mock(UserRepository.class);
    filter = new JwtFilter(jwt, users);
    chain = mock(FilterChain.class);
    req = new MockHttpServletRequest();
    req.addHeader("Authorization", "Bearer cokoliv");
    res = new MockHttpServletResponse();
    Claims claims = mock(Claims.class);
    // Claim admin=true v tokenu nesmí stačit — rozhoduje DB příznak.
    when(claims.get("typ", String.class)).thenReturn("access");
    when(claims.get("email", String.class)).thenReturn("a@b.cz");
    when(claims.get("admin", Boolean.class)).thenReturn(true);
    when(claims.getSubject()).thenReturn("5");
    when(jwt.parse("cokoliv")).thenReturn(claims);
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  private User user(boolean admin) {
    User u = new User();
    u.setId(5L);
    u.setEmail("a@b.cz");
    u.setAdmin(admin);
    return u;
  }

  @Test
  void odebrany_admin_nema_v_dbs_role_admin_porinani_tokenu() throws Exception {
    when(users.findByEmailIgnoreCase("a@b.cz")).thenReturn(Optional.of(user(false)));

    filter.doFilter(req, res, chain);

    var auth = SecurityContextHolder.getContext().getAuthentication();
    assertThat(auth).isNotNull();
    assertThat(auth.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_USER");
    verify(chain).doFilter(req, res);
  }

  @Test
  void admin_v_databazi_ma_role_admin() throws Exception {
    when(users.findByEmailIgnoreCase("a@b.cz")).thenReturn(Optional.of(user(true)));

    filter.doFilter(req, res, chain);

    var auth = SecurityContextHolder.getContext().getAuthentication();
    assertThat(auth.getAuthorities()).extracting(Object::toString)
        .containsExactlyInAnyOrder("ROLE_USER", "ROLE_ADMIN");
  }

  @Test
  void blokovany_uzivatel_se_zastavi_hned_s_403() throws Exception {
    User blocked = user(false);
    blocked.setBlockedAt(OffsetDateTime.now());
    when(users.findByEmailIgnoreCase("a@b.cz")).thenReturn(Optional.of(blocked));

    filter.doFilter(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(403);
    assertThat(res.getContentAsString()).contains("ACCOUNT_BLOCKED");
    verify(chain, never()).doFilter(req, res);
  }

  @Test
  void smazany_uzivatel_se_zastavi_hned_s_401() throws Exception {
    User deleted = user(false);
    deleted.setDeletedAt(OffsetDateTime.now());
    when(users.findByEmailIgnoreCase("a@b.cz")).thenReturn(Optional.of(deleted));

    filter.doFilter(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
    assertThat(res.getContentAsString()).contains("ACCOUNT_DELETED");
    verify(chain, never()).doFilter(req, res);
  }
}
