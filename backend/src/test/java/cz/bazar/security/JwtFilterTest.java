package cz.bazar.security;

import cz.bazar.security.TokenRevocationStore.AccessCheck;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Filtr ověří token lokálně + proti Redisu a do SQL DB vůbec nesahá. */
class JwtFilterTest {

  private JwtService jwt;
  private TokenRevocationStore store;
  private JwtFilter filter;
  private FilterChain chain;
  private MockHttpServletRequest req;
  private MockHttpServletResponse res;

  @BeforeEach
  void setUp() {
    jwt = new JwtService("test-secret-key-at-least-32-bytes-long!!", 15, 30);
    store = mock(TokenRevocationStore.class);
    filter = new JwtFilter(jwt, store);
    chain = mock(FilterChain.class);
    req = new MockHttpServletRequest();
    res = new MockHttpServletResponse();
    when(store.checkAccess(5L, "sid-1", 2L)).thenReturn(AccessCheck.OK);
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  private void bearer(String token) {
    req.addHeader("Authorization", "Bearer " + token);
  }

  @Test
  void admin_z_podepsaneho_tokenu_dostane_role_admin() throws Exception {
    bearer(jwt.accessToken(5L, "sid-1", 2L, java.util.Set.of("ADMIN")));

    filter.doFilter(req, res, chain);

    var auth = SecurityContextHolder.getContext().getAuthentication();
    assertThat(auth).isNotNull();
    assertThat(auth.getAuthorities()).extracting(Object::toString)
        .containsExactlyInAnyOrder("ROLE_USER", "ROLE_ADMIN");
    assertThat(((AuthPrincipal) auth.getPrincipal()).userId()).isEqualTo(5L);
    verify(chain).doFilter(req, res);
  }

  @Test
  void bezny_uzivatel_nema_admina() throws Exception {
    bearer(jwt.accessToken(5L, "sid-1", 2L, java.util.Set.of()));

    filter.doFilter(req, res, chain);

    var auth = SecurityContextHolder.getContext().getAuthentication();
    assertThat(auth.getAuthorities()).extracting(Object::toString).containsExactly("ROLE_USER");
  }

  @Test
  void blokovany_uzivatel_je_odmítnut_403() throws Exception {
    when(store.checkAccess(5L, "sid-1", 2L)).thenReturn(AccessCheck.BLOCKED);
    bearer(jwt.accessToken(5L, "sid-1", 2L, java.util.Set.of()));

    filter.doFilter(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(403);
    assertThat(res.getContentAsString()).contains("ACCOUNT_BLOCKED");
    verify(chain, never()).doFilter(req, res);
  }

  @Test
  void smazany_uzivatel_je_odmítnut_401() throws Exception {
    when(store.checkAccess(5L, "sid-1", 2L)).thenReturn(AccessCheck.DELETED);
    bearer(jwt.accessToken(5L, "sid-1", 2L, java.util.Set.of()));

    filter.doFilter(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
    assertThat(res.getContentAsString()).contains("ACCOUNT_DELETED");
    verify(chain, never()).doFilter(req, res);
  }

  @Test
  void odhlášená_session_je_odmítnuta_401() throws Exception {
    when(store.checkAccess(5L, "sid-1", 2L)).thenReturn(AccessCheck.SESSION_REVOKED);
    bearer(jwt.accessToken(5L, "sid-1", 2L, java.util.Set.of()));

    filter.doFilter(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
    assertThat(res.getContentAsString()).contains("SESSION_REVOKED");
    verify(chain, never()).doFilter(req, res);
  }

  @Test
  void stará_verze_po_změně_hesla_je_odmítnuta_401() throws Exception {
    when(store.checkAccess(5L, "sid-1", 2L)).thenReturn(AccessCheck.VERSION_MISMATCH);
    bearer(jwt.accessToken(5L, "sid-1", 2L, java.util.Set.of()));

    filter.doFilter(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(401);
    assertThat(res.getContentAsString()).contains("TOKEN_REVOKED");
    verify(chain, never()).doFilter(req, res);
  }

  @Test
  void nedostupný_redis_zpusobí_503_ni_ne_anonyma() throws Exception {
    when(store.checkAccess(5L, "sid-1", 2L)).thenThrow(new RuntimeException("redis down"));
    bearer(jwt.accessToken(5L, "sid-1", 2L, java.util.Set.of()));

    filter.doFilter(req, res, chain);

    assertThat(res.getStatus()).isEqualTo(503);
    assertThat(res.getContentAsString()).contains("AUTH_UNAVAILABLE");
    verify(chain, never()).doFilter(req, res);
  }

  @Test
  void stary_token_bez_sid_a_verze_neprojde() throws Exception {
    String oldFormat = io.jsonwebtoken.Jwts.builder()
        .subject("5")
        .claim("typ", "access")
        .claim("email", "a@b.cz")
        .expiration(new java.util.Date(System.currentTimeMillis() + 60_000))
        .signWith(io.jsonwebtoken.security.Keys.hmacShaKeyFor(
            "test-secret-key-at-least-32-bytes-long!!".getBytes(java.nio.charset.StandardCharsets.UTF_8)))
        .compact();
    bearer(oldFormat);

    filter.doFilter(req, res, chain);

    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    verify(store, never()).checkAccess(5L, "sid-1", 2L);
    verify(chain).doFilter(req, res);
  }

  @Test
  void refresh_token_neprojde_jako_access() throws Exception {
    bearer(jwt.refreshToken(5L, "jti-1", 2L));

    filter.doFilter(req, res, chain);

    assertThat(SecurityContextHolder.getContext().getAuthentication()).isNull();
    verify(store, never()).checkAccess(5L, "sid-1", 2L);
    verify(chain).doFilter(req, res);
  }
}
