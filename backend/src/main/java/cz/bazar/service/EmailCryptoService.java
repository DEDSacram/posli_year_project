package cz.bazar.service;

import cz.bazar.crypto.BlindIndexService;
import cz.bazar.crypto.envelope.EnvelopeCryptoService;
import cz.bazar.domain.User;
import org.springframework.stereotype.Service;

import java.util.List;

/** E-mailové pole uživatele: envelope šifra + HMAC blind index. */
@Service
public class EmailCryptoService {
  private final EnvelopeCryptoService crypto;
  private final BlindIndexService blind;

  public EmailCryptoService(EnvelopeCryptoService crypto, BlindIndexService blind) {
    this.crypto = crypto;
    this.blind = blind;
  }

  public record EncryptedEmail(byte[] encrypted, byte[] blindIndex, int keyVersion) {}

  public EncryptedEmail encrypt(String rawEmail) {
    String normalized = BlindIndexService.normalize(rawEmail);
    return new EncryptedEmail(
        crypto.encrypt(normalized),
        blind.activeHmac(normalized),
        blind.activeVersion());
  }

  public String decrypt(User user) {
    if (user == null || user.getEmailEnc() == null) return null;
    return crypto.decrypt(user.getEmailEnc());
  }

  public String decrypt(byte[] encrypted) {
    return encrypted == null ? null : crypto.decrypt(encrypted);
  }

  public List<byte[]> blindCandidates(String rawEmail) {
    return blind.candidates(rawEmail);
  }

  public byte[] activeBlindIndex(String rawEmail) {
    return blind.activeHmac(rawEmail);
  }

  public int activeBlindVersion() {
    return blind.activeVersion();
  }
}
