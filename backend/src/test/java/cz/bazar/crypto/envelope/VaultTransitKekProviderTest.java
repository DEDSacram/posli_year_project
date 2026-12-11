package cz.bazar.crypto.envelope;

import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.*;

/**
 * VaultTransitKekProvider proti falešnému Vaultu (JDK HttpServer):
 * AppRole login, wrap/unwrap/rewrap tvaru vault:vN:…, re-login při 403,
 * parsování JSON bez extra dependency.
 */
class VaultTransitKekProviderTest {

  private HttpServer server;
  private String addr;
  private final AtomicInteger logins = new AtomicInteger();
  private final AtomicInteger transitCalls = new AtomicInteger();
  /** příští transit volání vrátí 403 (simulace expirovaného tokenu) */
  private final AtomicBoolean rejectNextTransit = new AtomicBoolean(false);

  @BeforeEach
  void setUp() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    addr = "http://127.0.0.1:" + server.getAddress().getPort();

    server.createContext("/v1/auth/approle/login", exchange -> {
      logins.incrementAndGet();
      respond(exchange, 200, "{\"data\":{\"client_token\":\"test-token\",\"lease_duration\":3600}}");
    });

    server.createContext("/v1/transit/", exchange -> {
      transitCalls.incrementAndGet();
      if (rejectNextTransit.compareAndSet(true, false)) {
        respond(exchange, 403, "{\"errors\":[\"permission denied\"]}");
        return;
      }
      String path = exchange.getRequestURI().getPath();
      String body = switch (path) {
        case "/v1/transit/encrypt/seller-profile-kek" ->
            "{\"data\":{\"ciphertext\":\"vault:v1:QUFDSEVSRUR=\"}}";
        case "/v1/transit/decrypt/seller-profile-kek" ->
            "{\"data\":{\"plaintext\":\"" + Base64.getEncoder().encodeToString("DEK".getBytes()) + "\"}}";
        case "/v1/transit/rewrap/seller-profile-kek" ->
            "{\"data\":{\"ciphertext\":\"vault:v2:REWRAPPED\"}}";
        default -> "{}";
      };
      respond(exchange, 200, body);
    });

    server.start();
  }

  @AfterEach
  void tearDown() {
    if (server != null) server.stop(0);
  }

  private static void respond(com.sun.net.httpserver.HttpExchange exchange, int code, String body)
      throws java.io.IOException {
    byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
    exchange.getResponseHeaders().set("Content-Type", "application/json");
    exchange.sendResponseHeaders(code, bytes.length);
    try (OutputStream os = exchange.getResponseBody()) {
      os.write(bytes);
    }
  }

  private VaultTransitKekProvider provider() {
    return new VaultTransitKekProvider(addr, "seller-profile-kek", "role-id", "secret-id");
  }

  @Test
  void wrapReturnsVaultCiphertext() {
    byte[] wrapped = provider().wrap(new byte[32]);

    assertThat(new String(wrapped, StandardCharsets.UTF_8)).isEqualTo("vault:v1:QUFDSEVSRUR=");
  }

  @Test
  void unwrapDecodesVaultPlaintext() {
    byte[] dek = provider().unwrap("vault:v1:whatever".getBytes(StandardCharsets.UTF_8));

    assertThat(new String(dek, StandardCharsets.UTF_8)).isEqualTo("DEK");
  }

  @Test
  void rewrapReturnsNewCiphertext() {
    byte[] wrapped = provider().rewrap("vault:v1:old".getBytes(StandardCharsets.UTF_8));

    assertThat(new String(wrapped, StandardCharsets.UTF_8)).isEqualTo("vault:v2:REWRAPPED");
  }

  @Test
  void loginHappensOnceAndTokenIsReused() {
    VaultTransitKekProvider p = provider();
    p.wrap(new byte[32]);
    p.wrap(new byte[32]);
    p.unwrap("vault:v1:x".getBytes(StandardCharsets.UTF_8));

    // jediný login pro tři transit operace
    assertThat(logins.get()).isEqualTo(1);
    assertThat(transitCalls.get()).isEqualTo(3);
  }

  @Test
  void expiredTokenTriggersReloginAndRetry() {
    rejectNextTransit.set(true);
    VaultTransitKekProvider p = provider();

    byte[] wrapped = p.wrap(new byte[32]); // 403 → re-login → retry → OK

    assertThat(new String(wrapped, StandardCharsets.UTF_8)).isEqualTo("vault:v1:QUFDSEVSRUR=");
    assertThat(logins.get()).isEqualTo(2); // původní + nový login
  }

  @Test
  void missingCredsFailFast() {
    assertThatThrownBy(() -> new VaultTransitKekProvider(addr, "seller-profile-kek", "", ""))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("VAULT_ROLE_ID");
  }

  @Test
  void vaultUnreachableFailsFast() {
    assertThatThrownBy(() -> new VaultTransitKekProvider("http://127.0.0.1:1", "k", "r", "s")
        .wrap(new byte[32]))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Vault nedostupný");
  }

  @Test
  void jsonHelpersParseVaultResponses() {
    var root = VaultTransitKekProvider.parse("{\"data\":{\"ciphertext\":\"vault:v1:abc\"}}");
    assertThat(VaultTransitKekProvider.findText(root, "ciphertext")).isEqualTo("vault:v1:abc");
    assertThat(VaultTransitKekProvider.findLong(
        VaultTransitKekProvider.parse("{\"lease_duration\":3600}"), "lease_duration", -1))
        .isEqualTo(3600);
  }

  @Test
  void requestBodiesEscapeQuotesAndBackslashes() throws Exception {
    // secret_id s uvozovkou/zpětným lomítkem nesmí rozbít JSON požadavku
    var root = VaultTransitKekProvider.parse(
        VaultTransitKekProvider.toJson(java.util.Map.of("secret_id", "a\"b\\c")));
    assertThat(root.get("secret_id").asText()).isEqualTo("a\"b\\c");
  }
}