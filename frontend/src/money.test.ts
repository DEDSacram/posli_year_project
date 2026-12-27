import { describe, expect, it } from "vitest";
import {
  centsToCzk, czkToCents, formatCzk, formatCzkInput, normalizeCzkInput, parseCzkInput,
} from "./money";

describe("normalizeCzkInput", () => {
  it("přijme českou čárku, tečku i mezery v tisících", () => {
    expect(normalizeCzkInput("1999,9")).toBe("1999.90");
    expect(normalizeCzkInput("1 999,90")).toBe("1999.90");
    expect(normalizeCzkInput("1999.90")).toBe("1999.90");
    expect(normalizeCzkInput("100")).toBe("100");
    expect(normalizeCzkInput("0,01")).toBe("0.01");
  });

  it("odmítne víc než 2 desetinná místa, záporné a nečíselné vstupy", () => {
    expect(normalizeCzkInput("1.234")).toBeNull();
    expect(normalizeCzkInput("1,230")).toBeNull();
    expect(normalizeCzkInput("-5")).toBeNull();
    expect(normalizeCzkInput("abc")).toBeNull();
    expect(normalizeCzkInput("")).toBeNull();
    expect(normalizeCzkInput(null)).toBeNull();
  });
});

describe("formátování a haléře", () => {
  it("parseCzkInput vrátí number", () => {
    expect(parseCzkInput("1 999,90")).toBe(1999.9);
    expect(parseCzkInput("1.234")).toBeNull();
  });

  it("převod na haléře je bez float chyb", () => {
    expect(czkToCents(1999.9)).toBe(199990);
    expect(czkToCents(0.01)).toBe(1);
    expect(centsToCzk(czkToCents(1999.9) - czkToCents(1500.1))).toBe(499.8);
  });

  it("formátuje vstup vždy na 2 desetinná místa a bez vědecké notace", () => {
    expect(formatCzkInput(1999.9)).toBe("1999.90");
    expect(formatCzkInput(null)).toBe("");
  });

  it("zobrazí celé číslo bez desetinné části, jinak vždy 2 desetinná místa", () => {
    expect(formatCzk(1500)).toMatch(/^1\s500 Kč$/);
    expect(formatCzk(0)).toBe("0 Kč");
    expect(formatCzk(1999.9)).toMatch(/^1\s999,90 Kč$/);
    expect(formatCzk(0.5)).toBe("0,50 Kč");
    expect(formatCzk(0.05)).toBe("0,05 Kč");
    expect(formatCzk(1999.95)).toMatch(/^1\s999,95 Kč$/);
  });
});
