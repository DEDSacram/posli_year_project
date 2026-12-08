package cz.bazar.crypto.envelope;

import lombok.extern.slf4j.Slf4j;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;

/**
 * KEK v HashiCorp Vault Transit engine. Aplikace KNOWS jen AppRole creds
 * (role_id/secret_id z prostředí) a smí volat pouze {@code transit/encrypt},
 * {@code transit/decrypt} a {@code transit/rewrap} konkrétního klíče — policy
 * {@code app-transit} jim na nic jiného nedá právo. Plaintext KEK se nikdy
 * nezobrazí (Vault vrací jen zabalené ciphertexty ve tvaru {@code vault:vN:...}).
 *
 * <p>Wrapped DEK uložený v DB = UTF-8 bajty ciphertextu ({@code vault:v1:<b64>}).
 * Transit přijímá tento řetězec přímo při decrypt/rewrap, takže Base64 gymnastika
 * není nutná — base64 se používá jen pro odeslání plaintextu při wrap.
 */
@Slf4j
public class VaultTransitKekProvider implements KekProvider {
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
    this.keyName = keyName;
    this.roleId = roleId;
    this.secretId = secretId;
  }

  // ---------- AppRole auth ----------

  private synchronized void loginIfNeeded() {
    if (token != null && java.time.Instant.now().isBefore(tokenExpiresAt)) return;
    try {
      String body = json("role_id", roleId, "secret_id", secretId);
      String resp = post("/v1/auth/approle/login", body);
      String clientToken = extractString(resp, "client_token");
      long leaseSeconds = extractLong(resp, "lease_duration", 3600);
      if (clientToken == null) throw new IllegalStateException("Vault nevrátil client_token.");
      this.token = clientToken;
      // obnova 5 minut před expirací; re-login při 403 je stejně pokrytý
      this.tokenExpiresAt = java.time.Instant.now().plusSeconds(Math.min(leaseSeconds, 3600) - 300);
      log.debug("AppRole login do Vaultu OK (token platný ~{}s).", leaseSeconds);
    } catch (Exception e) {
      throw new IllegalStateException("Přihlášení do Vaultu (AppRole) selhalo: " + e.getMessage(), e);
    }
  }

  // ---------- transit operace ----------

  @Override
  public byte[] wrap(byte[] dek) {
    loginIfNeeded();
    String body = json("plaintext", Base64.getEncoder().encodeToString(dek));
    String ct = extractString(postTransit("encrypt", body), "ciphertext");
    if (ct == null) throw new IllegalStateException("Vault nevrátil ciphertext při wrap.");
    return ct.getBytes(StandardCharsets.UTF_8);
  }

  @Override
  public byte[] unwrap(byte[] wrappedDek) {
    loginIfNeeded();
    String body = json("ciphertext", new String(wrappedDek, StandardCharsets.UTF_8));
    String plaintextB64 = extractString(postTransit("decrypt", body), "plaintext");
    if (plaintextB64 == null) throw new IllegalStateException("Vault nevrátil plaintext při unwrap.");
    return Base64.getDecoder().decode(plaintextB64);
  }

  @Override
  public byte[] rewrap(byte[] wrappedDek) {
    loginIfNeeded();
    String body = json("ciphertext", new String(wrappedDek, StandardCharsets.UTF_8));
    String ct = extractString(postTransit("rewrap", body), "ciphertext");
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

  // ---------- minimalistické parsování JSON (bez extra dependency) ----------

  static String json(String... kvPairs) {
    StringBuilder sb = new StringBuilder("{");
    for (int i = 0; i < kvPairs.length; i += 2) {
      if (i > 0) sb.append(',');
      sb.append('"').append(kvPairs[i]).append("\":\"").append(kvPairs[i + 1]).append('"');
    }
    return sb.append('}').toString();
  }

  static String extractString(String json, String field) {
    String marker = "\"" + field + "\":\"";
    int start = json.indexOf(marker);
    if (start < 0) return null;
    int end = json.indexOf('"', start + marker.length());
    return end < 0 ? null : json.substring(start + marker.length(), end);
  }

  static long extractLong(String json, String field, long fallback) {
    String marker = "\"" + field + "\":";
    int start = json.indexOf(marker);
    if (start < 0) return fallback;
    int end = start + marker.length();
    int numEnd = end;
    while (numEnd < json.length() && (Character.isDigit(json.charAt(numEnd)) || json.charAt(numEnd) == '-')) numEnd++;
    try {
      return Long.parseLong(json.substring(end, numEnd));
    } catch (NumberFormatException e) {
      return fallback;
    }
  }
}