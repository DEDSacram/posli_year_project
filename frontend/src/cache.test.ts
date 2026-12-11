import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { createTtlCache } from "./cache";

beforeEach(() => {
  vi.useFakeTimers();
  vi.setSystemTime(new Date("2026-12-11T12:00:00Z"));
});

afterEach(() => {
  vi.useRealTimers();
});

describe("createTtlCache", () => {
  it("vrátí hodnotu před expirací a undefined po ní", () => {
    const cache = createTtlCache<string>(1000);
    cache.set(1, "a");
    expect(cache.get(1)).toBe("a");

    vi.setSystemTime(new Date("2026-12-11T12:00:01.001Z"));
    expect(cache.get(1)).toBeUndefined();
  });

  it("přepsání hodnoty prodlužuje expiraci", () => {
    const cache = createTtlCache<number>(1000);
    cache.set(1, 1);
    vi.setSystemTime(new Date("2026-12-11T12:00:00.500Z"));
    cache.set(1, 2);
    vi.setSystemTime(new Date("2026-12-11T12:00:01.200Z"));
    expect(cache.get(1)).toBe(2);
  });

  it("delete a clear fungují", () => {
    const cache = createTtlCache<number>(1000);
    cache.set(1, 1);
    cache.set(2, 2);
    cache.delete(1);
    expect(cache.get(1)).toBeUndefined();
    cache.clear();
    expect(cache.get(2)).toBeUndefined();
  });
});
