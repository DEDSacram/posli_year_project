package cz.bazar.crypto.envelope;

import org.mockito.Mockito;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicLong;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * Pomocník pro testy bez Vaultu: passthrough KEK (pseudo-wrap) a in-memory
 * registr klíčů. Stačí to pro ověření toku envelope šifrování; skutečné chování
 * Vaultu pokryje {@link VaultTransitKekProviderTest}.
 */
public final class TestSupport {
  private TestSupport() {}

  /** Passthrough KEK — wrap/unwrap vrací klíč jak je (jen pro testy). */
  public static KekProvider passthroughKek() {
    return new KekProvider() {
      @Override public byte[] wrap(byte[] dek) { return dek.clone(); }
      @Override public byte[] unwrap(byte[] wrapped) { return wrapped.clone(); }
      @Override public String name() { return "test-passthrough"; }
    };
  }

  /** Mock repozitáře klíčů s in-memory úložištěm. */
  public static DataEncryptionKeyRepository inMemoryRepo(List<DataEncryptionKey> store, AtomicLong seq) {
    DataEncryptionKeyRepository repo = Mockito.mock(DataEncryptionKeyRepository.class);
    when(repo.save(any(DataEncryptionKey.class))).thenAnswer(inv -> {
      DataEncryptionKey k = inv.getArgument(0);
      if (k.getId() == null) k.setId(seq.incrementAndGet());
      store.add(k);
      return k;
    });
    when(repo.countByDomainAndCohortAndStatus(anyString(), anyString(), anyString())).thenAnswer(inv ->
        store.stream()
            .filter(k -> k.getDomain().equals(inv.getArgument(0))
                && k.getCohort().equals(inv.getArgument(1))
                && k.getStatus().equals(inv.getArgument(2)))
            .count());
    when(repo.findFirstByDomainAndCohortAndStatusOrderByIdDesc(anyString(), anyString(), anyString())).thenAnswer(inv ->
        store.stream()
            .filter(k -> k.getDomain().equals(inv.getArgument(0))
                && k.getCohort().equals(inv.getArgument(1))
                && k.getStatus().equals(inv.getArgument(2)))
            .max(Comparator.comparing(DataEncryptionKey::getId)));
    when(repo.findByDomainAndCohort(anyString(), anyString())).thenAnswer(inv ->
        store.stream()
            .filter(k -> k.getDomain().equals(inv.getArgument(0)) && k.getCohort().equals(inv.getArgument(1)))
            .toList());
    when(repo.findByStatus(anyString())).thenAnswer(inv ->
        store.stream().filter(k -> k.getStatus().equals(inv.getArgument(0))).toList());
    when(repo.findById(anyLong())).thenAnswer(inv ->
        store.stream().filter(k -> k.getId().equals(inv.<Long>getArgument(0))).findFirst());
    when(repo.existsById(anyLong())).thenAnswer(inv ->
        store.stream().anyMatch(k -> k.getId().equals(inv.<Long>getArgument(0))));
    return repo;
  }

  /** Čerstvý EnvelopeCryptoService s bootstrapovaným DEK-em (id=1). */
  public static EnvelopeCryptoService newEnvelopeCrypto() {
    return newEnvelopeCrypto(new ArrayList<>());
  }

  public static EnvelopeCryptoService newEnvelopeCrypto(List<DataEncryptionKey> store) {
    KeyRegistryService registry = newRegistry(store);
    registry.bootstrap();
    return new EnvelopeCryptoService(registry);
  }

  /** Registr klíčů se sdíleným in-memory úložištěm (pro testy se svými klíči). */
  public static KeyRegistryService newRegistry(List<DataEncryptionKey> store) {
    return new KeyRegistryService(inMemoryRepo(store, new AtomicLong(0)), passthroughKek(), 300);
  }
}