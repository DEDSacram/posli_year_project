package cz.bazar.crypto.envelope;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;

import static org.assertj.core.api.Assertions.*;

/** Envelope šifrování: formát blobu, roundtrip, selhání při neznámém key_id. */
class EnvelopeCryptoServiceTest {

  private EnvelopeCryptoService crypto;

  @BeforeEach
  void setUp() {
    crypto = TestSupport.newEnvelopeCrypto();
  }

  @Test
  void encryptThenDecryptRoundTrip() {
    String iban = "CZ65 0800 0000 1920 0014 5399";
    byte[] blob = crypto.encrypt(iban);

    assertThat(blob).isNotEqualTo(iban.getBytes(StandardCharsets.UTF_8));
    assertThat(crypto.decrypt(blob)).isEqualTo(iban);
  }

  @Test
  void blobHasEnvelopeHeader() {
    // [key_id 8B][IV 12B][ct+tag] → delší než plaintext a začne se zapsaným DEK-em
    byte[] blob = crypto.encrypt("tajné číslo");
    assertThat(blob.length).isGreaterThanOrEqualTo(EnvelopeCryptoService.MIN_ENVELOPE_LEN);
    assertThat(crypto.isEnvelope(blob)).isTrue();

    // prvních 8 bajtů = key_id (1. DEK po bootstrapu)
    long keyId = java.nio.ByteBuffer.wrap(blob, 0, 8).getLong();
    assertThat(keyId).isEqualTo(1L);
  }

  @Test
  void nullStaysNull() {
    assertThat(crypto.encrypt((String) null)).isNull();
    assertThat(crypto.decrypt(null)).isNull();
    assertThat(crypto.encryptBytes(null)).isNull();
    assertThat(crypto.decryptBytes(null)).isNull();
  }

  @Test
  void bytesRoundTripForIdDocument() {
    byte[] doc = new byte[2048];
    new java.security.SecureRandom().nextBytes(doc);
    byte[] blob = crypto.encryptBytes(doc);
    assertThat(blob.length).isGreaterThan(doc.length); // + hlavička
    assertThat(crypto.decryptBytes(blob)).isEqualTo(doc);
  }

  @Test
  void tamperedCiphertextFailsDecrypt() {
    byte[] blob = crypto.encrypt("tajné");
    blob[blob.length - 1] ^= 0x01; // změna autentizačního tagu
    assertThatThrownBy(() -> crypto.decrypt(blob))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Dešifrování selhalo");
  }

  @Test
  void unknownKeyIdFailsLoudly() {
    // blob s platnou délkou, ale key_id, který neexistuje v registru →
    // není to envelope → fallback na legacy → selže (data jsou nečitelná, ne ticha)
    byte[] bogus = new byte[EnvelopeCryptoService.MIN_ENVELOPE_LEN];
    bogus[0] = 0x7F; bogus[1] = 0x7F; bogus[2] = 0x7F; bogus[3] = 0x7F;
    bogus[4] = 0x7F; bogus[5] = 0x7F; bogus[6] = 0x7F; bogus[7] = 0x7F; // key_id = obří číslo
    assertThat(crypto.isEnvelope(bogus)).isFalse();
    assertThatThrownBy(() -> crypto.decrypt(bogus))
        .isInstanceOf(Exception.class);
  }

  @Test
  void legacyBlobFallsBackToGlobalKey() {
    // Starý blob bez hlavičky [IV|ct] — dočasně čitelný globálním klíčem (dual-reading)
    byte[] legacyKey = Base64.getDecoder().decode(TestSupport.LEGACY_TAX_KEY);
    byte[] iv = new byte[12];
    byte[] ct = cz.bazar.crypto.AesGcmService.encryptWithKey(legacyKey, iv, "legacy data".getBytes(StandardCharsets.UTF_8));
    byte[] blob = new byte[12 + ct.length];
    System.arraycopy(iv, 0, blob, 0, 12);
    System.arraycopy(ct, 0, blob, 12, ct.length);

    assertThat(crypto.isEnvelope(blob)).isFalse();
    assertThat(crypto.decrypt(blob)).isEqualTo("legacy data");
  }
}