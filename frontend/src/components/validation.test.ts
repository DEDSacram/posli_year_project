import { describe, expect, it } from "vitest";
import { ibanValid, vDob, vEmail, vPrice } from "./validation";

describe("ibanValid (mod-97)", () => {
  it("přijímá platný český IBAN i s mezerami", () => {
    expect(ibanValid("CZ65 0800 0000 1920 0014 5399")).toBe(true);
  });

  it("odmítá chybný kontrolní součet", () => {
    expect(ibanValid("CZ6508000000192000145398")).toBe(false);
  });

  it("odmítá ne-IBAN vstupy", () => {
    expect(ibanValid("")).toBe(false);
    expect(ibanValid("12345")).toBe(false);
  });
});

describe("vDob", () => {
  it("dítě mladší 15 let odmítne, dospělého přijme", () => {
    const tenYearsAgo = new Date(Date.now() - 10 * 365.25 * 24 * 3600 * 1000)
      .toISOString().slice(0, 10);
    const thirtyYearsAgo = new Date(Date.now() - 30 * 365.25 * 24 * 3600 * 1000)
      .toISOString().slice(0, 10);
    expect(vDob(tenYearsAgo)).not.toBe("");
    expect(vDob(thirtyYearsAgo)).toBe("");
  });

  it("nesmyslné datum odmítne", () => {
    expect(vDob("ne-datum")).not.toBe("");
    expect(vDob("")).not.toBe("");
  });
});

describe("vPrice / vEmail", () => {
  it("cena v Kč s až 2 desetinnými místy v rozsahu 0,01–100 000 000", () => {
    expect(vPrice(100)).toBe("");
    expect(vPrice("1999,90")).toBe("");
    expect(vPrice("1999.9")).toBe("");
    expect(vPrice("0.01")).toBe("");
    expect(vPrice("100000000")).toBe("");
    expect(vPrice("100 000 000,00")).toBe("");
    expect(vPrice("")).not.toBe("");
    expect(vPrice(0)).not.toBe("");
    expect(vPrice("0.00")).not.toBe("");
    expect(vPrice(-5)).not.toBe("");
    expect(vPrice("100.5")).toBe("");
    expect(vPrice("100.50")).toBe("");
    expect(vPrice("100.501")).not.toBe("");
    expect(vPrice("1.234")).not.toBe("");
    expect(vPrice("0,001")).not.toBe("");
    expect(vPrice("abc")).not.toBe("");
    expect(vPrice(100_000_001)).not.toBe("");
    expect(vPrice("100000000.01")).not.toBe("");
  });

  it("e-mail musí mít platný tvar", () => {
    expect(vEmail("jan@email.cz")).toBe("");
    expect(vEmail("jan@")).not.toBe("");
    expect(vEmail("")).not.toBe("");
  });
});
