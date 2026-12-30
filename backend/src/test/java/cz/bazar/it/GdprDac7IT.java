package cz.bazar.it;

import com.fasterxml.jackson.databind.JsonNode;
import cz.bazar.crypto.envelope.EnvelopeCryptoService;
import cz.bazar.crypto.envelope.KeyRegistryService;
import cz.bazar.service.Dac7ArchiveService;
import cz.bazar.service.RetentionService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpMethod;
import org.springframework.http.ResponseEntity;

import java.sql.Timestamp;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;

/** Ověření nových GDPR/DAC7 kontrol: blind index, KYC object storage, RBAC, archiv, retence, audit. */
class GdprDac7IT extends AbstractIntegrationTest {

  @Autowired Dac7ArchiveService archive;
  @Autowired RetentionService retention;
  @Autowired KeyRegistryService keys;
  @Autowired EnvelopeCryptoService crypto;
  @Autowired cz.bazar.service.DataMigrationRunner migrationRunner;

  private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 5, 6, 7};

  private Account accountWithRoles(String email, String... roles) {
    Account a = registerAccount(email, "private");
    ResponseEntity<String> res = exchange(HttpMethod.PUT, "/admin/users/" + a.id() + "/roles",
        Map.of("roles", List.of(roles)), adminAccount().token());
    assertThat(res.getStatusCode().is2xxSuccessful()).as(res.getBody()).isTrue();
    return loginAccount(email);
  }

  private long insertListing(Account seller, String title, String status) {
    return jdbc.queryForObject("""
        insert into listings (seller_id, title, description, price_czk, category, condition, city,
                              seller_type_snapshot, status, created_at)
        values (?, ?, 'popis', 1500.50, 'ostatni', 'dobry', 'Praha', 'private', ?, now())
        returning id
        """, Long.class, seller.id(), title, status);
  }

  private long insertCompletedTransaction(long listingId, long buyerId, long sellerId, OffsetDateTime at) {
    return jdbc.queryForObject("""
        insert into transactions (listing_id, buyer_id, seller_id, price_czk, status,
                                  seller_type_snapshot, completed_at, confirmed_at)
        values (?, ?, ?, 1500.50, 'completed', 'private', ?, ?)
        returning id
        """, Long.class, listingId, buyerId, sellerId, Timestamp.from(at.toInstant()), Timestamp.from(at.toInstant()));
  }

  @Test
  void emailIsEncryptedAndBlindIndexed() {
    String email = "blind-index@t.cz";
    Account acc = registerAccount(email, "private");
    Map<String, Object> row = jdbc.queryForMap(
        "select email, email_enc, email_bidx, email_bidx_key_version from users where id = ?", acc.id());
    assertThat(row.get("email")).isNull();
    assertThat((byte[]) row.get("email_enc")).isNotEmpty();
    assertThat(new String((byte[]) row.get("email_enc"), java.nio.charset.StandardCharsets.UTF_8))
        .doesNotContain(email);
    assertThat((byte[]) row.get("email_bidx")).hasSize(32);
    assertThat(((Number) row.get("email_bidx_key_version")).intValue()).isEqualTo(1);

    // Login je case-insensitive přes blind index; duplicita se pozná podle HMAC.
    assertThat(loginAccount("BLIND-INDEX@T.CZ").id()).isEqualTo(acc.id());
    ResponseEntity<String> dup = exchange(HttpMethod.POST, "/auth/register",
        Map.of("email", email, "password", "heslo12345", "displayName", "Dup", "sellerType", "private"), null);
    assertThat(dup.getStatusCode().value()).isEqualTo(409);
    assertThat(dup.getBody()).contains("EMAIL_EXISTS");

    // Admin hledá přesně podle e-mailu přes blind index; výpis e-mail maskuje a audituje.
    JsonNode found = get("/admin/users?q=" + email, adminAccount().token());
    assertThat(found.get("data")).hasSize(1);
    assertThat(found.get("data").get(0).get("email").asText()).isEqualTo("b***@t.cz");
    JsonNode audit = get("/admin/audit?action=ADMIN_USERS_READ&limit=10", adminAccount().token());
    assertThat(audit.get("data")).isNotEmpty();
  }

  @Test
  void kycIsEncryptedInDatabaseAndServedByAuditedAdminEndpoint() {
    Account trader = registerAccount("kyc-db@t.cz", "trader");
    ResponseEntity<String> up = uploadDocument(trader.token());
    assertThat(up.getStatusCode().is2xxSuccessful()).as(up.getBody()).isTrue();

    List<Map<String, Object>> docs = jdbc.queryForList(
        "select content_enc, status, key_id from kyc_documents where user_id = ?", trader.id());
    assertThat(docs).hasSize(1);
    assertThat(docs.get(0).get("status")).isEqualTo("live");
    Object legacy = jdbc.queryForObject(
        "select id_doc_bytea from seller_tax_profile where user_id = ?", Object.class, trader.id());
    assertThat(legacy).isNull();

    byte[] stored = (byte[]) docs.get(0).get("content_enc");
    assertThat(stored).isNotEmpty();
    assertThat(stored.length).isGreaterThan(PNG.length);
    assertThat(stored[0]).isNotEqualTo(PNG[0]); // ciphertext, ne PNG

    // COMPLIANCE vidí doklad přes auditovaný admin endpoint; SUPPORT ne.
    Account compliance = accountWithRoles("kyc-compliance@t.cz", "COMPLIANCE");
    ResponseEntity<String> viewed = exchange(HttpMethod.GET,
        "/admin/verifications/" + trader.id() + "/document", null, compliance.token());
    assertThat(viewed.getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(viewed.getHeaders().getContentType().toString()).contains("image/png");
    assertThat(viewed.getHeaders().getFirst("Cache-Control")).contains("no-store");
    JsonNode audit = get("/admin/audit?action=TRADER_DOCUMENT_VIEWED&limit=10", compliance.token());
    assertThat(audit.get("data")).isNotEmpty();

    Account support = accountWithRoles("kyc-support@t.cz", "SUPPORT");
    assertThat(exchange(HttpMethod.GET, "/admin/verifications/" + trader.id() + "/document",
        null, support.token()).getStatusCode().value()).isEqualTo(403);
  }

  @Test
  void rolesAreStrictlySeparatedAndRoleChangeRevokesSessions() {
    Account support = accountWithRoles("rbac-support@t.cz", "SUPPORT");
    assertThat(exchange(HttpMethod.GET, "/admin/users", null, support.token()).getStatusCode().value()).isEqualTo(200);
    assertThat(exchange(HttpMethod.GET, "/admin/audit", null, support.token()).getStatusCode().value()).isEqualTo(403);
    assertThat(exchange(HttpMethod.GET, "/admin/verifications", null, support.token()).getStatusCode().value()).isEqualTo(403);
    assertThat(exchange(HttpMethod.GET, "/admin/dac7/summary?year=2025", null, support.token()).getStatusCode().value()).isEqualTo(403);

    Account compliance = accountWithRoles("rbac-compliance@t.cz", "COMPLIANCE");
    assertThat(exchange(HttpMethod.GET, "/admin/verifications", null, compliance.token()).getStatusCode().value()).isEqualTo(200);
    assertThat(exchange(HttpMethod.GET, "/admin/audit", null, compliance.token()).getStatusCode().value()).isEqualTo(200);
    assertThat(exchange(HttpMethod.GET, "/admin/users", null, compliance.token()).getStatusCode().value()).isEqualTo(403);
    assertThat(exchange(HttpMethod.GET, "/admin/dac7/summary?year=2025", null, compliance.token()).getStatusCode().value()).isEqualTo(403);

    Account finance = accountWithRoles("rbac-finance@t.cz", "FINANCE");
    assertThat(exchange(HttpMethod.GET, "/admin/dac7/summary?year=2025", null, finance.token()).getStatusCode().value()).isEqualTo(200);
    assertThat(exchange(HttpMethod.GET, "/admin/verifications", null, finance.token()).getStatusCode().value()).isEqualTo(403);
    assertThat(exchange(HttpMethod.GET, "/admin/users", null, finance.token()).getStatusCode().value()).isEqualTo(403);

    Account adminOnly = accountWithRoles("rbac-admin@t.cz", "ADMIN");
    assertThat(exchange(HttpMethod.GET, "/admin/encryption/status", null, adminOnly.token()).getStatusCode().value()).isEqualTo(200);
    assertThat(exchange(HttpMethod.GET, "/admin/users", null, adminOnly.token()).getStatusCode().value()).isEqualTo(200);
    assertThat(exchange(HttpMethod.GET, "/admin/verifications", null, adminOnly.token()).getStatusCode().value()).isEqualTo(403);
    assertThat(exchange(HttpMethod.GET, "/admin/dac7/summary?year=2025", null, adminOnly.token()).getStatusCode().value()).isEqualTo(403);

    // Změna role okamžitě zneplatní starý access token.
    ResponseEntity<String> changed = exchange(HttpMethod.PUT, "/admin/users/" + support.id() + "/roles",
        Map.of("roles", List.of("FINANCE")), adminAccount().token());
    assertThat(changed.getStatusCode().is2xxSuccessful()).isTrue();
    assertThat(exchange(HttpMethod.GET, "/admin/users", null, support.token()).getStatusCode().value()).isEqualTo(401);
    Account relogged = loginAccount("rbac-support@t.cz");
    assertThat(exchange(HttpMethod.GET, "/admin/dac7/summary?year=2025", null, relogged.token()).getStatusCode().value()).isEqualTo(200);
  }

  @Test
  void dac7ArchiveSurvivesDeletionAndIsCryptoShreddedAfterRetention() throws Exception {
    Account seller = registerAccount("dac7-archive-seller@t.cz", "trader");
    fillSellerProfile(seller.token(), "trader");
    Account buyer = registerAccount("dac7-archive-buyer@t.cz", "private");
    int year = 2020;
    OffsetDateTime completed = OffsetDateTime.parse("2020-06-01T10:00:00+02:00");
    long listingId = insertListing(seller, "Archivovaný kočárek", "completed");
    long txId = insertCompletedTransaction(listingId, buyer.id(), seller.id(), completed);
    archive.backfill();

    String admin = adminAccount().token();
    JsonNode summaryBefore = get("/admin/dac7/summary?year=" + year, admin);
    assertThat(summaryBefore.get("sellers").toString())
        .contains("Jan Novák", "dac7-archive-seller@t.cz", "CZ6508000000192000145399");

    assertThat(exchange(HttpMethod.DELETE, "/users/me", null, seller.token()).getStatusCode().is2xxSuccessful()).isTrue();

    Map<String, Object> user = jdbc.queryForMap(
        "select email_enc, email_bidx, display_name, deleted_at from users where id = ?", seller.id());
    assertThat(user.get("email_enc")).isNull();
    assertThat(user.get("email_bidx")).isNull();
    assertThat(user.get("display_name")).isEqualTo("Smazaný uživatel");
    assertThat(user.get("deleted_at")).isNotNull();
    assertThat(jdbc.queryForObject("select count(*) from seller_tax_profile where user_id = ?", Integer.class, seller.id()))
        .isZero();
    Map<String, Object> archivedKyc = jdbc.queryForMap(
        "select status, content_enc, key_id from kyc_documents where user_id = ?", seller.id());
    assertThat(archivedKyc.get("status")).isEqualTo("archived");
    assertThat((byte[]) archivedKyc.get("content_enc")).isNotEmpty();
    assertThat(((Number) archivedKyc.get("key_id")).longValue())
        .isNotEqualTo(jdbc.queryForObject(
            "select id from data_encryption_keys where domain='seller_profile' and status='active'", Long.class));
    assertThat(jdbc.queryForObject("select title from listings where id = ?", String.class, listingId))
        .isEqualTo("Smazaný inzerát");

    // Výkaz po výmazu živého účtu musí být stále kompletní z archivu.
    JsonNode summaryAfter = get("/admin/dac7/summary?year=" + year, admin);
    assertThat(summaryAfter.get("sellers")).isEqualTo(summaryBefore.get("sellers"));

    byte[] payload = jdbc.queryForObject(
        "select payload_enc from archive.dac7_sales where transaction_id = ?", byte[].class, txId);
    Long keyId = jdbc.queryForObject(
        "select id from data_encryption_keys where domain = 'dac7_archive' and cohort = '2020'", Long.class);
    // Simulace uplynutí retence: označíme řádky této cohorty jako expirované.
    jdbc.update("update archive.dac7_sales set retention_until = ? where user_id = ?",
        Timestamp.from(OffsetDateTime.now().minusDays(1).toInstant()), seller.id());
    jdbc.update("update archive.dac7_sellers set retention_until = ? where user_id = ?",
        Timestamp.from(OffsetDateTime.now().minusDays(1).toInstant()), seller.id());
    jdbc.update("update kyc_documents set retention_until = ? where user_id = ?",
        Timestamp.from(OffsetDateTime.now().minusDays(1).toInstant()), seller.id());
    kycPurgeExpired();
    archive.expireArchive(OffsetDateTime.now());

    assertThat(jdbc.queryForObject("select count(*) from archive.dac7_sales where user_id = ?", Integer.class, seller.id()))
        .isZero();
    assertThat(jdbc.queryForObject("select status from kyc_documents where user_id = ?", String.class, seller.id()))
        .isEqualTo("deleted");
    Map<String, Object> expiredKyc = jdbc.queryForMap(
        "select status, content_enc from kyc_documents where user_id = ?", seller.id());
    assertThat(expiredKyc.get("status")).isEqualTo("deleted");
    assertThat(expiredKyc.get("content_enc")).isNull();
    Map<String, Object> key = jdbc.queryForMap(
        "select status, wrapped_dek from data_encryption_keys where id = ?", keyId);
    assertThat(key.get("status")).isEqualTo("destroyed");
    assertThat(key.get("wrapped_dek")).isNull();
    assertThatThrownBy(() -> crypto.decryptBytes(payload)).isInstanceOf(IllegalStateException.class);
    assertThat(archive.collect(year, true)).isEmpty();
  }

  @Autowired cz.bazar.service.KycService kycService;

  private void kycPurgeExpired() {
    kycService.purgeExpiredArchived(OffsetDateTime.now());
  }

  @Test
  void deletionWithoutSalesPurgesKycAndProfile() {
    Account solo = registerAccount("no-sale-delete@t.cz", "trader");
    fillSellerProfile(solo.token(), "trader");
    assertThat((byte[]) jdbc.queryForObject(
        "select content_enc from kyc_documents where user_id = ? and status = 'live'", byte[].class, solo.id()))
        .isNotEmpty();

    assertThat(exchange(HttpMethod.DELETE, "/users/me", null, solo.token()).getStatusCode().is2xxSuccessful()).isTrue();

    assertThat(jdbc.queryForObject("select count(*) from seller_tax_profile where user_id = ?", Integer.class, solo.id()))
        .isZero();
    assertThat(jdbc.queryForObject("select count(*) from kyc_documents where user_id = ? and status <> 'deleted'",
        Integer.class, solo.id())).isZero();
    assertThat(jdbc.queryForObject("select count(*) from archive.dac7_sales where user_id = ?", Integer.class, solo.id()))
        .isZero();
    Map<String, Object> purged = jdbc.queryForMap(
        "select status, content_enc from kyc_documents where user_id = ?", solo.id());
    assertThat(purged.get("status")).isEqualTo("deleted");
    assertThat(purged.get("content_enc")).isNull();
  }

  @Test
  void retentionDeletesPhotosAndChatsAfterSale() {
    Account seller = registerAccount("retention-seller@t.cz", "private");
    Account buyer = registerAccount("retention-buyer@t.cz", "private");
    long listingId = insertListing(seller, "Retenční věc", "completed");
    long txId = insertCompletedTransaction(listingId, buyer.id(), seller.id(),
        OffsetDateTime.now().minusDays(120));
    jdbc.update("insert into listing_images (listing_id, data, mime, sort_order) values (?, ?, 'image/png', 0)",
        listingId, PNG);
    long convId = jdbc.queryForObject("""
        insert into conversations (listing_id, buyer_id, seller_id, created_at)
        values (?, ?, ?, now()) returning id
        """, Long.class, listingId, buyer.id(), seller.id());
    jdbc.update("insert into messages (conversation_id, sender_id, body_text, sent_at) values (?, ?, 'ahoj', now())",
        convId, buyer.id());

    retention.run(OffsetDateTime.now());

    assertThat(jdbc.queryForObject("select count(*) from listing_images where listing_id = ?", Integer.class, listingId))
        .isZero();
    assertThat(jdbc.queryForObject("select count(*) from messages where conversation_id = ?", Integer.class, convId))
        .isZero();
    assertThat(jdbc.queryForObject("select count(*) from conversations where id = ?", Integer.class, convId))
        .isZero();
    // Transakce samotná (DAC7 důkaz) zůstává.
    assertThat(jdbc.queryForObject("select count(*) from transactions where id = ?", Integer.class, txId)).isOne();
  }

  @Test
  void gdprExportIncludesReceivedMessagesAndIsAudited() {
    Account seller = registerAccount("export-msg-seller@t.cz", "private");
    Account buyer = registerAccount("export-msg-buyer@t.cz", "private");
    long listingId = insertListing(seller, "Export věc", "active");
    long convId = jdbc.queryForObject("""
        insert into conversations (listing_id, buyer_id, seller_id, created_at)
        values (?, ?, ?, now()) returning id
        """, Long.class, listingId, buyer.id(), seller.id());
    jdbc.update("insert into messages (conversation_id, sender_id, body_text, sent_at) values (?, ?, 'zpráva od kupce', now())",
        convId, buyer.id());

    JsonNode export = get("/users/me/export", seller.token());
    assertThat(export.get("messagesReceived").toString()).contains("zpráva od kupce");
    assertThat(export.has("reservations")).isTrue();
    JsonNode audit = get("/admin/audit?action=GDPR_EXPORT&limit=10", adminAccount().token());
    assertThat(audit.get("data")).isNotEmpty();
  }


  @Test
  void startupMigrationConvertsLegacyEmailAndKycWithoutLoss() {
    // Simulace dat z předchozí verze: plaintextový e-mail + KYC blob v DB.
    String email = "legacy-migrate@t.cz";
    jdbc.update("""
        insert into users (email, password_hash, display_name, seller_type, created_at, auth_version)
        values (?, 'hash', 'Legacy', 'trader', now(), 0)
        """, email);
    long legacyId = jdbc.queryForObject("select id from users where email = ?", Long.class, email);
    Account trader = registerAccount("legacy-kyc@t.cz", "trader");
    byte[] encLegacyDoc = crypto.encryptBytes(PNG);
    jdbc.update("insert into seller_tax_profile (user_id, id_doc_bytea) values (?, ?)", trader.id(), encLegacyDoc);

    migrationRunner.run(new org.springframework.boot.DefaultApplicationArguments(new String[]{}));

    Map<String, Object> migrated = jdbc.queryForMap(
        "select email, email_enc, email_bidx from users where id = ?", legacyId);
    assertThat(migrated.get("email")).isNull();
    assertThat((byte[]) migrated.get("email_enc")).isNotEmpty();
    assertThat((byte[]) migrated.get("email_bidx")).hasSize(32);
    assertThat(jdbc.queryForObject("select id_doc_bytea from seller_tax_profile where user_id = ?",
        Object.class, trader.id())).isNull();
    assertThat(jdbc.queryForObject("select count(*) from kyc_documents where user_id = ? and status = 'live'",
        Integer.class, trader.id())).isOne();
    assertThat((byte[]) jdbc.queryForObject(
        "select content_enc from kyc_documents where user_id = ? and status = 'live'", byte[].class, trader.id()))
        .isNotEmpty();
  }

  @Test
  void auditLogIsAppendOnly() {
    get("/admin/audit?limit=1", adminAccount().token());
    assertThatThrownBy(() -> jdbc.update("update audit_log set action = 'HACKED' where id = (select min(id) from audit_log)"))
        .isInstanceOf(DataAccessException.class);
    assertThatThrownBy(() -> jdbc.update("delete from audit_log where id = (select min(id) from audit_log)"))
        .isInstanceOf(DataAccessException.class);
  }
}
