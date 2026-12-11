package cz.bazar.crypto.envelope;

import cz.bazar.crypto.AesGcmService;
import cz.bazar.domain.SellerTaxProfile;
import cz.bazar.repository.SellerTaxProfileRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/**
 * Migrace legacy dat: přefází staré řádky pod DEK, zašifruje plaintext doklad,
 * je idempotentní (druhé spuštění nic nemění) a hlásí stav, když klíč chybí.
 */
class LegacyMigrationServiceTest {

  private SellerTaxProfileRepository profiles;
  private List<DataEncryptionKey> keyStore;
  private LegacyMigrationService service;
  private AesGcmService legacy;
  private EnvelopeCryptoService envelope;
  private KeyRegistryService registry;

  @BeforeEach
  void setUp() {
    profiles = mock(SellerTaxProfileRepository.class);
    keyStore = new ArrayList<>();
    registry = TestSupport.newRegistry(keyStore);
    registry.bootstrap(); // id=1
    legacy = TestSupport.legacyCrypto();
    envelope = new EnvelopeCryptoService(registry, legacy);
    service = new LegacyMigrationService(profiles, envelope, registry, legacy);
    when(profiles.save(any(SellerTaxProfile.class))).thenAnswer(inv -> inv.getArgument(0));
  }

  /** Profil s daty zašifrovanými globálním klíčem + plaintext dokladem (současný bug). */
  private SellerTaxProfile legacyProfile() {
    SellerTaxProfile p = new SellerTaxProfile();
    p.setUserId(42L);
    p.setFullName(legacy.encrypt("Jan Novák"));
    p.setDateOfBirth(legacy.encrypt("1990-05-05"));
    p.setStreet(legacy.encrypt("Dlouhá 12"));
    p.setCity(legacy.encrypt("Praha"));
    p.setPostalCode(legacy.encrypt("110 00"));
    p.setCountry(legacy.encrypt("CZ"));
    p.setIban(legacy.encrypt("CZ6508000000192000145399"));
    p.setIdDoc(plaintextDoc()); // plaintext PNG doklad!
    return p;
  }

  @Test
  void migratesLegacyFieldsAndPlaintextDocument() {
    SellerTaxProfile p = legacyProfile();
    when(profiles.findAll(any(org.springframework.data.domain.Pageable.class))).thenAnswer(inv -> new org.springframework.data.domain.PageImpl<>(List.of(p)));

    Map<String, Object> res = service.migrateNow();

    assertThat(res).containsEntry("migratedFields", 7).containsEntry("encryptedIdDocs", 1);

    // všechna pole jsou nyní envelope bloby a dávají se přečíst
    assertThat(envelope.decrypt(p.getFullName())).isEqualTo("Jan Novák");
    assertThat(envelope.decrypt(p.getIban())).isEqualTo("CZ6508000000192000145399");
    assertThat(envelope.decryptBytes(p.getIdDoc())).isEqualTo(plaintextDoc());
    verify(profiles).save(p);
  }

  @Test
  void isIdempotentSecondRunChangesNothing() {
    SellerTaxProfile p = legacyProfile();
    when(profiles.findAll(any(org.springframework.data.domain.Pageable.class))).thenAnswer(inv -> new org.springframework.data.domain.PageImpl<>(List.of(p)));

    service.migrateNow();
    String firstName = new String(p.getFullName());
    String ibann = new String(p.getIban());
    String doc = new String(p.getIdDoc());

    Map<String, Object> second = service.migrateNow();

    assertThat(second).containsEntry("migratedFields", 0).containsEntry("encryptedIdDocs", 0);
    assertThat(new String(p.getFullName())).isEqualTo(firstName);   // bez double-encryption
    assertThat(new String(p.getIban())).isEqualTo(ibann);
    assertThat(new String(p.getIdDoc())).isEqualTo(doc);
  }

  @Test
  void alreadyEnvelopeProfilesAreSkipped() {
    // profil už plně smigrovaný (envelope z TestSupport)
    SellerTaxProfile p = new SellerTaxProfile();
    p.setUserId(7L);
    p.setFullName(envelope.encrypt("Jméno"));
    p.setCity(envelope.encrypt("Brno"));
    p.setIdDoc(envelope.encryptBytes(new byte[]{1, 2, 3}));
    when(profiles.findAll(any(org.springframework.data.domain.Pageable.class))).thenAnswer(inv -> new org.springframework.data.domain.PageImpl<>(List.of(p)));

    Map<String, Object> res = service.migrateNow();

    assertThat(res).containsEntry("migratedFields", 0).containsEntry("encryptedIdDocs", 0);
    assertThat(envelope.decrypt(p.getFullName())).isEqualTo("Jméno");
    verify(profiles, never()).save(any());
  }

  @Test
  void missingLegacyKeyReportsUnmigratable() {
    LegacyMigrationService noKey = new LegacyMigrationService(profiles,
        new EnvelopeCryptoService(registry, new AesGcmService("")), registry, new AesGcmService(""));
    SellerTaxProfile p = legacyProfile();
    when(profiles.findAll(any(org.springframework.data.domain.Pageable.class))).thenAnswer(inv -> new org.springframework.data.domain.PageImpl<>(List.of(p)));

    Map<String, Object> res = noKey.migrateNow();

    // textová pole bez legacy klíče NEJSOU migrována (zůstávají nedotčená)
    assertThat(res).containsEntry("unmigratableNoLegacyKey", 7);
    assertThat(legacy.decrypt(p.getFullName())).isEqualTo("Jan Novák");

    // plaintext doklad se ale ZAŠIFRUJE I BEZ legacy klíče (nepotřebuje ho)
    assertThat(envelope.decryptBytes(p.getIdDoc())).isEqualTo(plaintextDoc());
  }

  @Test
  void statusCountsRemainingLegacyFields() {
    SellerTaxProfile legacyRow = legacyProfile();
    SellerTaxProfile migratedRow = new SellerTaxProfile();
    migratedRow.setUserId(8L);
    migratedRow.setFullName(envelope.encrypt("Klid"));
    when(profiles.findAll(any(org.springframework.data.domain.Pageable.class))).thenAnswer(inv -> new org.springframework.data.domain.PageImpl<>(List.of(legacyRow, migratedRow)));

    Map<String, Object> before = service.status();
    assertThat(before).containsEntry("legacyFieldsRemaining", 8L); // 7 polí + idDoc

    service.migrateNow();
    Map<String, Object> after = service.status();
    assertThat(after).containsEntry("legacyFieldsRemaining", 0L);
    assertThat(after).containsEntry("legacyKeyAvailable", true);
  }

  /** Realistický plaintext doklad: PNG hlavička + obsah. */
  private static byte[] plaintextDoc() {
    byte[] magic = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A};
    byte[] body = "obsah dokladu".getBytes(StandardCharsets.UTF_8);
    byte[] out = new byte[magic.length + body.length];
    System.arraycopy(magic, 0, out, 0, magic.length);
    System.arraycopy(body, 0, out, magic.length, body.length);
    return out;
  }

  @Test
  void corruptDocumentIsLeftUntouchedAndCountedFailed() {
    SellerTaxProfile p = new SellerTaxProfile();
    p.setUserId(99L);
    byte[] corrupt = new byte[40];
    java.util.Arrays.fill(corrupt, (byte) 7); // žádná magická hlavička, žádná platná legacy šifra
    p.setIdDoc(corrupt.clone());
    when(profiles.findAll(any(org.springframework.data.domain.Pageable.class))).thenAnswer(inv -> new org.springframework.data.domain.PageImpl<>(List.of(p)));

    Map<String, Object> res = service.migrateNow();

    assertThat(res).containsEntry("failed", 1).containsEntry("encryptedIdDocs", 0);
    assertThat(p.getIdDoc()).isEqualTo(corrupt);
  }
}
