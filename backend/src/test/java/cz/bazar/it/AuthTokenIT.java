package cz.bazar.it;

import com.fasterxml.jackson.databind.JsonNode;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Životní cyklus refresh tokenů přes HTTP: rotace, reuse, odhlášení. */
class AuthTokenIT extends AbstractIntegrationTest {

  private record Pair(long id, String access, String refresh) {}

  private Pair registerPair(String email) {
    JsonNode json = post("/auth/register", Map.of(
        "email", email, "password", "heslo12345", "displayName", "Token User",
        "sellerType", "private"), null);
    return new Pair(json.get("id").asLong(), json.get("token").asText(), json.get("refreshToken").asText());
  }

  private String registerRefresh(String email) {
    return registerPair(email).refresh();
  }

  private ResponseEntity<String> refresh(String token) {
    return exchange(HttpMethod.POST, "/auth/refresh", Map.of("refreshToken", token), null);
  }

  private ResponseEntity<String> protectedCall(String token) {
    return exchange(HttpMethod.GET, "/listings/mine", null, token);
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
    assertThat(setCookie).contains("bazar_refresh=").contains("HttpOnly").contains("Path=/;");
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

  @Test
  void logoutRevokesAccessOnlyOfThatSession() {
    Pair first = registerPair("logout-access@t.cz");
    ResponseEntity<String> login = exchange(HttpMethod.POST, "/auth/login",
        Map.of("email", "logout-access@t.cz", "password", "heslo12345"), null);
    String secondAccess = body(login).get("token").asText();

    assertThat(protectedCall(first.access()).getStatusCode().value()).isEqualTo(200);
    assertThat(exchange(HttpMethod.POST, "/auth/logout",
        Map.of("refreshToken", first.refresh()), null).getStatusCode().value()).isEqualTo(204);

    ResponseEntity<String> firstAfter = protectedCall(first.access());
    assertThat(firstAfter.getStatusCode().value()).isEqualTo(401);
    assertThat(firstAfter.getBody()).contains("SESSION_REVOKED");
    assertThat(refresh(first.refresh()).getStatusCode().value()).isEqualTo(401);
    // Druhá session stejného uživatele zůstává platná.
    assertThat(protectedCall(secondAccess).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void reuseRefreshTokenuOdvolaIhnedAccessTokenyRodiny() {
    Pair first = registerPair("reuse-access@t.cz");
    ResponseEntity<String> rotated = refresh(first.refresh());
    assertThat(rotated.getStatusCode().value()).isEqualTo(200);
    String secondAccess = body(rotated).get("token").asText();
    String secondRefresh = body(rotated).get("refreshToken").asText();

    // Starý refresh → reuse; celá rodina včetně obou access tokenů přestane platit.
    assertThat(refresh(first.refresh()).getStatusCode().value()).isEqualTo(401);
    assertThat(protectedCall(first.access()).getStatusCode().value()).isEqualTo(401);
    assertThat(protectedCall(secondAccess).getStatusCode().value()).isEqualTo(401);
    assertThat(refresh(secondRefresh).getStatusCode().value()).isEqualTo(401);
  }

  @Test
  void changePasswordRevokesAllTokensAndAllowsLoginWithNewPassword() {
    Pair pair = registerPair("change-pass@t.cz");
    ResponseEntity<String> changed = exchange(HttpMethod.POST, "/auth/change-password",
        Map.of("currentPassword", "heslo12345", "newPassword", "noveheslo12345"), pair.access());
    assertThat(changed.getStatusCode().value()).isEqualTo(204);

    ResponseEntity<String> oldAccess = protectedCall(pair.access());
    assertThat(oldAccess.getStatusCode().value()).isEqualTo(401);
    assertThat(oldAccess.getBody()).contains("TOKEN_REVOKED");
    assertThat(refresh(pair.refresh()).getStatusCode().value()).isEqualTo(401);

    ResponseEntity<String> oldLogin = exchange(HttpMethod.POST, "/auth/login",
        Map.of("email", "change-pass@t.cz", "password", "heslo12345"), null);
    assertThat(oldLogin.getStatusCode().value()).isEqualTo(401);

    ResponseEntity<String> newLogin = exchange(HttpMethod.POST, "/auth/login",
        Map.of("email", "change-pass@t.cz", "password", "noveheslo12345"), null);
    assertThat(newLogin.getStatusCode().value()).isEqualTo(200);
    String newAccess = body(newLogin).get("token").asText();
    assertThat(protectedCall(newAccess).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void changePasswordRequiresAuthenticationAndCurrentPassword() {
    Pair pair = registerPair("change-pass-wrong@t.cz");
    assertThat(exchange(HttpMethod.POST, "/auth/change-password",
        Map.of("currentPassword", "heslo12345", "newPassword", "noveheslo12345"), null)
        .getStatusCode().value()).isEqualTo(401);

    ResponseEntity<String> wrong = exchange(HttpMethod.POST, "/auth/change-password",
        Map.of("currentPassword", "spatneheslo", "newPassword", "noveheslo12345"), pair.access());
    assertThat(wrong.getStatusCode().value()).isEqualTo(400);
    assertThat(wrong.getBody()).contains("INVALID_CURRENT_PASSWORD");
    // Neúspěšný pokus nesmí odhlásit uživatele.
    assertThat(protectedCall(pair.access()).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void accountDeletionRevokesAccessAndRefreshTokens() {
    Pair pair = registerPair("delete-revoke@t.cz");
    assertThat(exchange(HttpMethod.DELETE, "/users/me", null, pair.access())
        .getStatusCode().is2xxSuccessful()).isTrue();

    ResponseEntity<String> access = protectedCall(pair.access());
    assertThat(access.getStatusCode().value()).isEqualTo(401);
    assertThat(access.getBody()).contains("ACCOUNT_DELETED");

    ResponseEntity<String> refresh = refresh(pair.refresh());
    assertThat(refresh.getStatusCode().value()).isEqualTo(401);
    assertThat(refresh.getBody()).contains("ACCOUNT_DELETED");
  }

  @Test
  void blockRevokesAccessAndRefreshAndUnblockRestoresOnlyAccessUntilExpiry() {
    Pair pair = registerPair("block-redis@t.cz");
    Account admin = adminAccount();

    assertThat(exchange(HttpMethod.POST, "/admin/users/" + pair.id() + "/block",
        Map.of("reason", "test"), admin.token()).getStatusCode().value()).isEqualTo(200);

    ResponseEntity<String> blockedAccess = protectedCall(pair.access());
    assertThat(blockedAccess.getStatusCode().value()).isEqualTo(403);
    assertThat(blockedAccess.getBody()).contains("ACCOUNT_BLOCKED");
    ResponseEntity<String> blockedRefresh = refresh(pair.refresh());
    assertThat(blockedRefresh.getStatusCode().value()).isEqualTo(403);
    assertThat(blockedRefresh.getBody()).contains("ACCOUNT_BLOCKED");

    assertThat(exchange(HttpMethod.POST, "/admin/users/" + pair.id() + "/unblock",
        null, admin.token()).getStatusCode().value()).isEqualTo(200);

    // Starý access se dle návrhu vrátí, refresh řádek zůstává odvolaný.
    assertThat(protectedCall(pair.access()).getStatusCode().value()).isEqualTo(200);
    assertThat(refresh(pair.refresh()).getStatusCode().value()).isEqualTo(401);
    ResponseEntity<String> loginAgain = exchange(HttpMethod.POST, "/auth/login",
        Map.of("email", "block-redis@t.cz", "password", "heslo12345"), null);
    assertThat(loginAgain.getStatusCode().value()).isEqualTo(200);
    assertThat(protectedCall(body(loginAgain).get("token").asText()).getStatusCode().value()).isEqualTo(200);
  }
}
