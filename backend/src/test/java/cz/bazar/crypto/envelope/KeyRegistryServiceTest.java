package cz.bazar.crypto.envelope;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.*;

/** KeyRegistryService: bootstrap prvního DEK-u, cache s TTL, rotace DEK. */
class KeyRegistryServiceTest {

  private List<DataEncryptionKey> store;
  private DataEncryptionKeyRepository repo;
  private KeyRegistryService registry;
  private KekProvider kek;
  private final List<String> unwrapCalls = new ArrayList<>();

  @BeforeEach
  void setUp() {
    store = new ArrayList<>();
    kek = new KekProvider() {
      @Override public byte[] wrap(byte[] dek) { unwrapCalls.add("wrap"); return dek.clone(); }
      @Override public byte[] unwrap(byte[] wrapped) { unwrapCalls.add("unwrap"); return wrapped.clone(); }
      @Override public String name() { return "test"; }
    };
    repo = TestSupport.inMemoryRepo(store, new java.util.concurrent.atomic.AtomicLong(0));
    registry = new KeyRegistryService(repo, kek, 300);
  }

  @Test
  void bootstrapInsertsFirstActiveKey() {
    registry.bootstrap();

    assertThat(store).hasSize(1);
    assertThat(store.get(0).getStatus()).isEqualTo(DataEncryptionKey.STATUS_ACTIVE);
    assertThat(store.get(0).getDomain()).isEqualTo("seller_profile");
  }

  @Test
  void bootstrapIsIdempotent() {
    registry.bootstrap();
    registry.bootstrap();

    assertThat(store).hasSize(1); // druhý bootstrap nic nepřidá
  }

  @Test
  void getActiveKeyReturnsBootstrapedKey() {
    registry.bootstrap();
    KeyRegistryService.ActiveKey active = registry.getActiveKey();

    assertThat(active.id()).isEqualTo(1L);
    assertThat(active.dek()).hasSize(32);
  }

  @Test
  void cacheAvoidsRepeatedUnwrap() {
    registry.bootstrap();
    long id = registry.getActiveKey().id(); // první načtení → unwrap
    unwrapCalls.clear();                     // vyprázdnit log, cache zůstává

    registry.getKey(id); // hit z cache
    registry.getKey(id); // hit z cache

    assertThat(unwrapCalls).isEmpty(); // žádné další unwrap volání
  }

  @Test
  void cacheMissUnwrapsOnce() {
    registry.bootstrap();
    long id = registry.getActiveKey().id();
    unwrapCalls.clear();

    // nový registr = prázdná cache → první getKey volá unwrap jen jednou
    KeyRegistryService fresh = new KeyRegistryService(repo, kek, 300);
    fresh.getKey(id);

    assertThat(unwrapCalls).containsExactly("unwrap");
  }

  @Test
  void rotateArchivesOldAndActivatesNew() {
    registry.bootstrap();
    long oldId = registry.getActiveKey().id();

    long newId = registry.rotateDek();

    assertThat(newId).isGreaterThan(oldId);
    assertThat(store.stream().filter(k -> k.getStatus().equals(DataEncryptionKey.STATUS_ACTIVE)).count())
        .isEqualTo(1);
    assertThat(store.stream().filter(k -> k.getId().equals(oldId)).findFirst().get().getStatus())
        .isEqualTo(DataEncryptionKey.STATUS_RETIRED);
    // starý DEK je stále čitelný (hlavička blobů ho odkazuje)
    assertThat(registry.getKey(oldId)).hasSize(32);
  }

  @Test
  void unknownKeyIdFailsLoudly() {
    registry.bootstrap();

    assertThatThrownBy(() -> registry.getKey(999L))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("neexistuje");
  }

  @Test
  void archiveCohortKeyIsSeparateAndCanBeDestroyed() {
    registry.bootstrap();
    KeyRegistryService.ActiveKey archiveKey = registry.getOrCreateArchiveKey(2026);
    assertThat(archiveKey.id()).isNotEqualTo(registry.getActiveKey().id());
    assertThat(archiveKey.dek()).hasSize(32);
    assertThat(registry.getOrCreateArchiveKey(2026).id()).isEqualTo(archiveKey.id()); // stejný cohort

    registry.destroyKey(archiveKey.id());

    assertThatThrownBy(() -> registry.getKey(archiveKey.id()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("zničen");
    assertThat(registry.keyExists(archiveKey.id())).isFalse();
    // live klíč zůstal nedotčený
    assertThat(registry.getActiveKey().dek()).hasSize(32);
  }
}
