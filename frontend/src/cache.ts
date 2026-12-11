/**
 * Jednoduchá paměťová cache s expirací — hodnoty po TTL samy zastarají,
 * takže se po mutaci na serveru (nová recenze, rezervace) nemusí ručně
 * zneplatňovat a selhané dotazy se neukládají navždy.
 */
export interface TtlCache<V> {
  get(key: number): V | undefined;
  set(key: number, value: V): void;
  delete(key: number): void;
  clear(): void;
}

export function createTtlCache<V>(ttlMs: number): TtlCache<V> {
  const store = new Map<number, { value: V; expiresAt: number }>();
  return {
    get(key) {
      const entry = store.get(key);
      if (!entry) return undefined;
      if (Date.now() > entry.expiresAt) {
        store.delete(key);
        return undefined;
      }
      return entry.value;
    },
    set(key, value) {
      store.set(key, { value, expiresAt: Date.now() + ttlMs });
    },
    delete(key) {
      store.delete(key);
    },
    clear() {
      store.clear();
    },
  };
}
