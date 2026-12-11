package cz.bazar.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Životní cyklus refresh tokenů přes HTTP: rotace, reuse, odhlášení. */
class AuthTokenIT extends AbstractIntegrationTest {

  private String registerRefresh(String email) {
    JsonNode body = post("/auth/register", Map.of(
        "email", email, "password", "heslo12345", "displayName", "Token User",
        "sellerType", "private"), null);
    return body.get("refreshToken").asText();
  }

  private ResponseEntity<String> refresh(String token) {
    return exchange(HttpMethod.POST, "/auth/refresh", Map.of("refreshToken", token), null);
  }

  @Test
  void refreshRotatesAndReuseKillsFamily() {
    String r1 = registerRefresh("rotace@t.cz");

    ResponseEntity<String> second = refresh(r1);
    assertThat(second.getStatusCode().is2xxSuccessful()).isTrue();
    String r2 = body(second).get("refreshToken").asText();
    assertThat(r2).isNotEqualTo(r1);

    // reuse starého tokenu -> 401 a zabitá celá rodina (platí i pro r2)
    assertThat(refresh(r1).getStatusCode().value()).isEqualTo(401);
    assertThat(refresh(r2).getStatusCode().value()).isEqualTo(401);
  }

  @Test
  void logoutRevokesRefreshToken() {
    String r1 = registerRefresh("odhlaseni@t.cz");

    ResponseEntity<String> out = exchange(HttpMethod.POST, "/auth/logout",
        Map.of("refreshToken", r1), null);
    assertThat(out.getStatusCode().value()).isEqualTo(204);

    assertThat(refresh(r1).getStatusCode().value()).isEqualTo(401);
  }

  private static String cookiePair(ResponseEntity<String> res) {
    String setCookie = res.getHeaders().getFirst(org.springframework.http.HttpHeaders.SET_COOKIE);
    assertThat(setCookie).isNotNull();
    return setCookie.split(";")[0];
  }

  @Test
  void registerSetsHttpOnlyRefreshCookie() {
    ResponseEntity<String> res = exchange(HttpMethod.POST, "/auth/register", Map.of(
        "email", "cookie-reg@t.cz", "password", "heslo12345", "displayName", "Cookie",
        "sellerType", "private"), null);
    assertThat(res.getStatusCode().value()).isEqualTo(201);
    String setCookie = res.getHeaders().getFirst(org.springframework.http.HttpHeaders.SET_COOKIE);
    assertThat(setCookie).contains("bazar_refresh=").contains("HttpOnly").contains("Path=/auth");
  }

  @Test
  void refreshViaCookieOnly() {
    ResponseEntity<String> reg = exchange(HttpMethod.POST, "/auth/register", Map.of(
        "email", "cookie-refresh@t.cz", "password", "heslo12345", "displayName", "Cookie",
        "sellerType", "private"), null);
    String cookie = cookiePair(reg);

    org.springframework.http.HttpHeaders h = new org.springframework.http.HttpHeaders();
    h.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
    h.add(org.springframework.http.HttpHeaders.COOKIE, cookie);
    ResponseEntity<String> refreshed = rest.exchange(url("/auth/refresh"), HttpMethod.POST,
        new org.springframework.http.HttpEntity<>("{}", h), String.class);

    assertThat(refreshed.getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(body(refreshed).get("token").asText()).isNotBlank();
    // rotovaná cookie je jiná než původní
    assertThat(cookiePair(refreshed)).isNotEqualTo(cookie);
  }

  @Test
  void logoutViaCookieClearsAndRevokes() {
    ResponseEntity<String> reg = exchange(HttpMethod.POST, "/auth/register", Map.of(
        "email", "cookie-logout@t.cz", "password", "heslo12345", "displayName", "Cookie",
        "sellerType", "private"), null);
    String cookie = cookiePair(reg);

    org.springframework.http.HttpHeaders h = new org.springframework.http.HttpHeaders();
    h.setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
    h.add(org.springframework.http.HttpHeaders.COOKIE, cookie);
    ResponseEntity<String> out = rest.exchange(url("/auth/logout"), HttpMethod.POST,
        new org.springframework.http.HttpEntity<>("{}", h), String.class);
    assertThat(out.getStatusCode().value()).isEqualTo(204);
    assertThat(out.getHeaders().getFirst(org.springframework.http.HttpHeaders.SET_COOKIE))
        .contains("Max-Age=0");

    // stejná cookie už neobnoví session
    ResponseEntity<String> again = rest.exchange(url("/auth/refresh"), HttpMethod.POST,
        new org.springframework.http.HttpEntity<>("{}", h), String.class);
    assertThat(again.getStatusCode().value()).isEqualTo(401);
  }

  @Test
  void garbageRefreshTokenIs401Not500() {
    ResponseEntity<String> res = refresh("zadny-token");
    assertThat(res.getStatusCode().value()).isEqualTo(401);
    assertThat(res.getBody()).contains("INVALID_TOKEN");
  }
}
