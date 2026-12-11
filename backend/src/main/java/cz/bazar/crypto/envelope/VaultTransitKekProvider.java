package cz.bazar.crypto.envelope;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.Map;

/**
 * KEK v HashiCorp Vault Transit engine. Aplikace zná jen AppRole creds
 * (role_id/secret_id z prostředí) a smí volat pouze {@code transit/encrypt},
 * {@code transit/decrypt} a {@code transit/rewrap} konkrétního klíče — policy
 * {@code app-transit} jim na nic jiného nedá právo. Plaintext KEK se nikdy
 * nezobrazí (Vault vrací jen zabalené ciphertexty ve tvaru {@code vault:vN:...}).
 *
 * <p>Wrapped DEK uložený v DB = UTF-8 bajty ciphertextu ({@code vault:v1:<b64>}).
 * Transit přijímá tento řetězec přímo při decrypt/rewrap, takže Base64 gymnastika
 * není nutná — base64 se používá jen pro odeslání plaintextu při wrap.
 *
 * <p>Komunikace jde přes HTTP na privátní Docker síti (viz vault.hcl) — Vault
 * port se nikdy nesmí publikovat mimo síť; pro jiné než lokální nasazení je
 * vyžadováno HTTPS (adresa se pak zadá jako https://…).
 */
@Slf4j
public class VaultTransitKekProvider implements KekProvider {
  private static final ObjectMapper JSON = new ObjectMapper();

  private final String addr;
  private final String keyName;
  private final String roleId;
  private final String secretId;
  private final HttpClient http = HttpClient.newBuilder()
      .connectTimeout(Duration.ofSeconds(5))
      .build();

  private volatile String token;
  private volatile java.time.Instant tokenExpiresAt = java.time.Instant.MIN;

  public VaultTransitKekProvider(String addr, String keyName, String roleId, String secretId) {
    if (addr == null || addr.isBlank()) throw new IllegalStateException("Chybí VAULT_ADDR.");
    if (keyName == null || keyName.isBlank()) throw new IllegalStateException("Chybí VAULT_KEY_NAME.");
    if (roleId == null || roleId.isBlank() || secretId == null || secretId.isBlank()) {
      throw new IllegalStateException(
          "Vault je povinný (VAULT_ENABLED=true), ale chybí VAULT_ROLE_ID/VAULT_SECRET_ID. "
          + "Zkontrolujte logy Vaultu (docker compose logs vault) — AppRole credentials by "
          + "měly být v /vault/secrets/approle.env (generuje je Vault kontejner).");
    }
    this.addr = addr.replaceAll("/+$", "");
    if (this.addr.startsWith("http://")) {
      log.warn("Vault používá nešifrované HTTP ({}). Přijatelné jen v privátní síti; "
          + "Vault port nikdy nepublikujte mimo Docker síť.", this.addr);
    }
    this.keyName = keyName;
    this.roleId = roleId;
    this.secretId = secretId;
  }

  // ---------- AppRole auth ----------

  private synchronized void loginIfNeeded() {
    if (token != null && java.time.Instant.now().isBefore(tokenExpiresAt)) return;
    try {
      String body = toJson(Map.of("role_id", roleId, "secret_id", secretId));
      JsonNode root = parse(post("/v1/auth/approle/login", body));
      String clientToken = findText(root, "client_token");
      if (clientToken == null) clientToken = findText(root, "token_id");
      long leaseSeconds = findLong(root, "lease_duration", 3600);
      if (clientToken == null || clientToken.isBlank()) {
        throw new IllegalStateException("Vault nevrátil client_token.");
      }
      this.token = clientToken;
      // Obnova s předstihem: u krátkých lease aspoň polovina životnosti (min. 30 s),
      // nikdy záporná doba (dřív lease<300 znamenal re-login při každém volání).
      long ttl = leaseSeconds <= 0 ? 3600 : leaseSeconds;
      long usable = Math.max(30, Math.min(ttl, 3600) - Math.min(300, ttl / 2));
      this.tokenExpiresAt = java.time.Instant.now().plusSeconds(usable);
      log.debug("AppRole login do Vaultu OK (token použitelný ~{}s z lease {}s).", usable, ttl);
    } catch (IllegalStateException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException("Přihlášení do Vaultu (AppRole) selhalo: " + e.getMessage(), e);
    }
  }

  // ---------- transit operace ----------

  @Override
  public byte[] wrap(byte[] dek) {
    loginIfNeeded();
    String body = toJson(Map.of("plaintext", Base64.getEncoder().encodeToString(dek)));
    String ct = findText(parse(postTransit("encrypt", body)), "ciphertext");
    if (ct == null) throw new IllegalStateException("Vault nevrátil ciphertext při wrap.");
    return ct.getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public byte[] unwrap(byte[] wrappedDek) {
    loginIfNeeded();
    String body = toJson(Map.of("ciphertext", new String(wrappedDek, StandardCharsets.UTF_8)));
    String plaintextB64 = findText(parse(postTransit("decrypt", body)), "plaintext");
    if (plaintextB64 == null) throw new IllegalStateException("Vault nevrátil plaintext při unwrap.");
    return Base64.getDecoder().decode(plaintextB64);
  }

  @Override
  public byte[] rewrap(byte[] wrappedDek) {
    loginIfNeeded();
    String body = toJson(Map.of("ciphertext", new String(wrappedDek, StandardCharsets.UTF_8)));
    String ct = findText(parse(postTransit("rewrap", body)), "ciphertext");
    if (ct == null) throw new IllegalStateException("Vault nevrátil ciphertext při rewrap.");
    return ct.getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public String name() {
    return "vault-transit(" + keyName + ")";
  }

  private String postTransit(String operation, String body) {
    String response = post("/v1/transit/" + operation + "/" + keyName, body);
    if (response == null) { // 403 = token expiroval → re-login a jeden retry
      token = null;
      tokenExpiresAt = java.time.Instant.MIN;
      loginIfNeeded();
      response = post("/v1/transit/" + operation + "/" + keyName, body);
      if (response == null) {
        throw new IllegalStateException("Vault odmítl token i po novém přihlášení (403). "
            + "Zkontrolujte AppRole policy a TTL tokenu.");
      }
    }
    return response;
  }

  private String post(String path, String body) {
    HttpRequest req = HttpRequest.newBuilder(URI.create(addr + path))
        .header("Content-Type", "application/json")
        .header("X-Vault-Token", token == null ? "" : token)
        .POST(HttpRequest.BodyPublishers.ofString(body))
        .timeout(Duration.ofSeconds(10))
        .build();
    try {
      HttpResponse<String> res = http.send(req, HttpResponse.BodyHandlers.ofString());
      if (res.statusCode() == 403) return null; // signalizuje re-login
      if (res.statusCode() / 100 != 2) {
        throw new IllegalStateException("Vault " + path + " → HTTP " + res.statusCode() + ": " + res.body());
      }
      return res.body();
    } catch (IOException e) {
      throw new IllegalStateException("Vault nedostupný (" + addr + "): " + e.getMessage(), e);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw new IllegalStateException("Přerušené volání Vaultu.", e);
    }
  }

  // ---------- JSON přes Jackson (žádné ruční skládání/parsování) ----------

  static String toJson(Map<String, String> fields) {
    try {
      return JSON.writeValueAsString(fields);
    } catch (Exception e) {
      throw new IllegalStateException("Serializace požadavku do Vaultu selhala.", e);
    }
  }

  static JsonNode parse(String json) {
    try {
      return JSON.readTree(json);
    } catch (Exception e) {
      throw new IllegalStateException("Neplatná odpověď Vaultu.", e);
    }
  }

  /** První textová hodnota pole libovolně hluboko (Vault vrací různé tvary obálek). */
  static String findText(JsonNode node, String field) {
    if (node == null) return null;
    if (node.hasNonNull(field) && node.get(field).isValueNode()) {
      return node.get(field).asText();
    }
    for (JsonNode child : node) {
      String found = findText(child, field);
      if (found != null) return found;
    }
    return null;
  }

  static long findLong(JsonNode node, String field, long fallback) {
    String v = findText(node, field);
    if (v == null) return fallback;
    try {
      return Long.parseLong(v.trim());
    } catch (NumberFormatException e) {
      return fallback;
    }
  }
}
