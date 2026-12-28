import { describe, expect, it } from "vitest";
import {
  fromIsoDate, ibanValid, parseCzechDate, vDob, vEmail, vPrice,
} from "./validation";

const pad = (n: number) => String(n).padStart(2, "0");
const toCzech = (d: Date) => `${pad(d.getDate())}.${pad(d.getMonth() + 1)}.${d.getFullYear()}`;
const yearsAgo = (n: number) => {
  const d = new Date();
  d.setFullYear(d.getFullYear() - n);
  return d;
};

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

describe("parseCzechDate / fromIsoDate", () => {
  it("převede české datum na ISO a zpět", () => {
    expect(parseCzechDate("05.05.1990")).toBe("1990-05-05");
    expect(parseCzechDate("5. 5. 1990")).toBe("1990-05-05");
    expect(fromIsoDate("1990-05-05")).toBe("05.05.1990");
  });

  it("hlídá existující dny a přestupné roky", () => {
    expect(parseCzechDate("29.02.2000")).toBe("2000-02-29");
    expect(parseCzechDate("29.02.2001")).toBeNull();
    expect(parseCzechDate("31.04.2000")).toBeNull();
    expect(parseCzechDate("00.01.2000")).toBeNull();
    expect(parseCzechDate("10.13.2000")).toBeNull();
    expect(parseCzechDate("ne-datum")).toBeNull();
    expect(parseCzechDate("")).toBeNull();
  });
});

describe("vDob", () => {
  it("dítě mladší 15 let odmítne, dospělého přijme", () => {
    expect(vDob(toCzech(yearsAgo(10)))).not.toBe("");
    expect(vDob(toCzech(yearsAgo(30)))).toBe("");
  });

  it("vyžaduje český formát a existující datum", () => {
    expect(vDob("")).not.toBe("");
    expect(vDob("1990-05-05")).not.toBe("");
    expect(vDob("ne-datum")).not.toBe("");
    expect(vDob("31.04.1990")).not.toBe("");
    expect(vDob("05.05.1990")).toBe("");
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
