package cz.bazar.it;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;

import java.util.Map;

/**
 * Společná základna integračních testů: celý kontext Spring Boot včetně
 * PostgreSQL v Testcontainers (ParadeDB image, aby byly dostupné i extenze
 * pg_search / earthdistance / citext jako v produkci) a Liquibase schéma z V1–V10.
 *
 * <p>Kontejner se spouští ručně v statickém bloku, ne anotací {@code @Container}:
 * Spring kontext se mezi testovacími třídami cachuje, takže kontejner musí zůstat
 * živý po celý JVM. {@code @Testcontainers} by ho po každé třídě zastavil.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
public abstract class AbstractIntegrationTest {

  static final PostgreSQLContainer<?> DB;
  /** Redis pro revocation klíče (blokace, změna hesla, logout). */
  @SuppressWarnings("resource")
  static final GenericContainer<?> REDIS;
  /** Dočasný KEK soubor pro IT testy (Vault v testech neběží — viz app.encryption.*). */
  static final java.nio.file.Path KEK_FILE;
  static final java.nio.file.Path KYC_DIR;
  static final String BLIND_INDEX_KEY;

  static {
    REDIS = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine")).withExposedPorts(6379);
    REDIS.start();
    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
      try {
        REDIS.stop();
      } catch (RuntimeException ignored) {
        // kontejner umí být ukončen spolu s JVM
      }
    }));
    DB = new PostgreSQLContainer<>(
        // ParadeDB je PostgreSQL + extenze pg_search/cube/earthdistance, které produkce používá.
        // Připnutý digest = stejný build jako produkční compose (pgdata formát).
        DockerImageName.parse("paradedb/paradedb@sha256:188591a0bc317beb2c6d6d3f9ef0cb3e859d09ecc15a71dda5e9a027876686cf")
            .asCompatibleSubstituteFor("postgres"));
    DB.start();
    Runtime.getRuntime().addShutdownHook(new Thread(() -> {
      try {
        DB.stop();
      } catch (RuntimeException ignored) {
        // kontejner umí být ukončen spolu s JVM
      }
    }));
    try {
      KEK_FILE = java.nio.file.Files.createTempFile("it-kek", ".bin");
      byte[] kek = new byte[32];
      new java.security.SecureRandom().nextBytes(kek);
      java.nio.file.Files.write(KEK_FILE, kek);
      KEK_FILE.toFile().deleteOnExit();
      KYC_DIR = java.nio.file.Files.createTempDirectory("it-kyc");
      KYC_DIR.toFile().deleteOnExit();
      byte[] bidxKey = new byte[32];
      new java.security.SecureRandom().nextBytes(bidxKey);
      BLIND_INDEX_KEY = "1:" + java.util.Base64.getEncoder().encodeToString(bidxKey);
    } catch (java.io.IOException e) {
      throw new IllegalStateException("Nelze vytvořit dočasné klíče pro testy.", e);
    }
  }

  @DynamicPropertySource
  static void props(DynamicPropertyRegistry r) {
    r.add("spring.datasource.url", DB::getJdbcUrl);
    r.add("spring.datasource.username", DB::getUsername);
    r.add("spring.datasource.password", DB::getPassword);
    r.add("spring.data.redis.host", REDIS::getHost);
    r.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
    r.add("app.jwt.secret", () -> "it-secret-key-min-32-bytes-long-0123456789");
    // Testy zakládají desítky účtů za sekundu — limity by je zastavily.
    // Jejich chování je pokryto samostatnými testy, ne náhodnou neshodou pořadí.
    r.add("app.rate-limit.enabled", () -> "false");
    // Envelope šifrování: Vault v IT testech není — DEGRADED lokální KEK soubor.
    r.add("app.encryption.vault-enabled", () -> "false");
    r.add("app.encryption.kek-local-file", () -> KEK_FILE.toString());
    r.add("app.email.blind-index-keys", () -> BLIND_INDEX_KEY);
    r.add("app.storage.local-dir", () -> KYC_DIR.toString());
    r.add("app.retention.cron", () -> "-");
    r.add("app.encryption.live-rotation-cron", () -> "-");
  }

  @LocalServerPort
  int port;

  @Autowired
  TestRestTemplate rest;

  @Autowired
  JdbcTemplate jdbc;

  protected final ObjectMapper mapper = new ObjectMapper();

  // ---------- pomocné metody pro volání API ----------

  protected String url(String path) {
    return "http://localhost:" + port + path;
  }

  protected JsonNode get(String path, String token) {
    return body(exchange(HttpMethod.GET, path, null, token));
  }

  protected JsonNode post(String path, Object payload, String token) {
    return body(exchange(HttpMethod.POST, path, payload, token));
  }

  protected JsonNode patch(String path, Object payload, String token) {
    return body(exchange(HttpMethod.PATCH, path, payload, token));
  }

  protected ResponseEntity<String> exchange(HttpMethod method, String path, Object payload, String token) {
    HttpHeaders h = new HttpHeaders();
    h.setContentType(MediaType.APPLICATION_JSON);
    if (token != null) h.setBearerAuth(token);
    return rest.exchange(url(path), method, new HttpEntity<>(payload, h), String.class);
  }

  protected JsonNode body(ResponseEntity<String> res) {
    try {
      return res.getBody() == null ? mapper.createObjectNode() : mapper.readTree(res.getBody());
    } catch (Exception e) {
      throw new IllegalStateException("Rozmazaná odpověď: " + res.getBody(), e);
    }
  }

  /** Založený účet: ID uživatele a přihlašovací token. */
  public record Account(long id, String token) {}

  private static final String TEST_ADMIN_EMAIL = "admin@bazar.cz";
  private static final String PASSWORD = "heslo12345";

  protected Account registerAccount(String email, String sellerType) {
    ResponseEntity<String> res = exchange(HttpMethod.POST, "/auth/register",
        Map.of("email", email, "password", PASSWORD, "displayName", "Uživatel " + sellerType,
            "sellerType", sellerType), null);
    if (!res.getStatusCode().is2xxSuccessful()) {
      throw new IllegalStateException("Registrace selhala: " + res.getBody());
    }
    JsonNode json = body(res);
    return new Account(json.get("id").asLong(), json.get("token").asText());
  }

  /** Založí uživatele a vrátí jeho přihlašovací token. */
  protected String registerUser(String email, String sellerType) {
    return registerAccount(email, sellerType).token();
  }

  protected Account loginAccount(String email) {
    ResponseEntity<String> res = exchange(HttpMethod.POST, "/auth/login",
        Map.of("email", email, "password", PASSWORD), null);
    if (!res.getStatusCode().is2xxSuccessful()) {
      throw new IllegalStateException("Přihlášení selhalo: " + res.getBody());
    }
    JsonNode json = body(res);
    return new Account(json.get("id").asLong(), json.get("token").asText());
  }

  /**
   * Testovací administrátor: účet nejdřív zaregistruje jako běžného uživatele,
   * pak mu ručně přiřadí všechny role v DB a znovu se přihlásí, aby nový access
   * token nesl role claim. Všechny IT třídy sdílejí jednu databázi, proto je
   * volání idempotentní.
   */
  protected synchronized Account adminAccount() {
    if (admin == null) {
      ResponseEntity<String> res = exchange(HttpMethod.POST, "/auth/register",
          Map.of("email", TEST_ADMIN_EMAIL, "password", PASSWORD, "displayName", "Administrátor",
              "sellerType", "private"), null);
      Account account = res.getStatusCode().is2xxSuccessful()
          ? accountOf(body(res)) : loginAccount(TEST_ADMIN_EMAIL);
      for (String role : new String[]{"SUPPORT", "COMPLIANCE", "FINANCE", "ADMIN"}) {
        jdbc.update("INSERT INTO user_roles(user_id, role) VALUES (?, ?) ON CONFLICT DO NOTHING",
            account.id(), role);
      }
      admin = loginAccount(TEST_ADMIN_EMAIL);
    }
    return admin;
  }

  private static Account admin;

  private static Account accountOf(JsonNode json) {
    return new Account(json.get("id").asLong(), json.get("token").asText());
  }

  /**
   * Vyplní daňový profil (nutný pro inzeráty nad DAC7 prahem a vždy pro obchodníka).
   * Obchodník musí mít nahraný doklad ještě před uložením profilu, proto se doklad
   * vloží jako první (bez profilu ho endpoint přijme a vytvoří minimální záznam).
   */
  protected void fillSellerProfile(String token, String sellerType) {
    if ("trader".equals(sellerType)) uploadDocument(token);
    Map<String, Object> payload = new java.util.LinkedHashMap<>();
    payload.put("sellerType", sellerType);
    payload.put("fullName", "Jan Novák");
    payload.put("dateOfBirth", "1990-05-05");
    payload.put("street", "Dlouhá 12");
    payload.put("city", "Praha");
    payload.put("postalCode", "110 00");
    payload.put("country", "CZ");
    payload.put("iban", "CZ6508000000192000145399");
    if ("trader".equals(sellerType)) {
      payload.put("ico", "12345678");
      payload.put("selfCertification", true);
    }
    ResponseEntity<String> res = exchange(HttpMethod.PATCH, "/users/me/seller-info", payload, token);
    if (!res.getStatusCode().is2xxSuccessful()) {
      throw new IllegalStateException("seller-info selhalo: " + res.getBody());
    }
  }

  /** Nahraje obrázek dokladu totožnosti (nutné před dokončením profilu obchodníka). */
  protected ResponseEntity<String> uploadDocument(String token) {
    byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0, 0, 0, 0};
    MultiValueMap<String, Object> form = new LinkedMultiValueMap<>();
    form.add("file", new ByteArrayResource(png) {
      @Override
      public String getFilename() {
        return "doklad.png";
      }
    });
    HttpHeaders h = new HttpHeaders();
    h.setContentType(MediaType.MULTIPART_FORM_DATA);
    h.setBearerAuth(token);
    return rest.exchange(url("/users/me/id-document"), HttpMethod.POST,
        new org.springframework.http.HttpEntity<>(form, h), String.class);
  }
}