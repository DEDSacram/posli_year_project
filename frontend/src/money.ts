/**
 * Práce s cenou v Kč s haléři. Backend posílá i přijímá `priceCzk` jako JSON
 * number s nejvýš 2 desetinnými místy; v klientu držíme peníze pro výpočty
 * v celých haléřích, aby nevznikaly chyby plovoucí čárky.
 */

export const PRICE_MIN = 0.01;
export const PRICE_MAX = 100_000_000;

const czkIntegerFormatter = new Intl.NumberFormat("cs-CZ", {
  minimumFractionDigits: 0,
  maximumFractionDigits: 0,
});

const czkDecimalFormatter = new Intl.NumberFormat("cs-CZ", {
  minimumFractionDigits: 2,
  maximumFractionDigits: 2,
});

/**
 * Převede uživatelský zápis ceny (čárka i tečka, mezery jako oddělovač tisíců)
 * na kanonický string s tečkou a nejvýš 2 desetinnými místy. Vrací `null`, když
 * vstup není nezáporné číslo s nejvýš 2 desetinnými místy.
 */
export function normalizeCzkInput(raw: unknown): string | null {
  const s = String(raw ?? "")
    .trim()
    .replace(/[\s\u00a0\u202f]/g, "")
    .replace(",", ".");
  if (!/^\d+(\.\d{1,2})?$/.test(s)) return null;
  const [intPart, frac = ""] = s.split(".");
  const intNorm = intPart.replace(/^0+(?=\d)/, "");
  if (!frac) return intNorm;
  return `${intNorm}.${frac.padEnd(2, "0")}`;
}

/** Cena z uživatelského vstupu jako number (v Kč), nebo `null` při neplatném tvaru. */
export function parseCzkInput(raw: unknown): number | null {
  const normalized = normalizeCzkInput(raw);
  return normalized == null ? null : Number(normalized);
}

/** Cena z API / formuláře na celé haléře (bezpečné celé číslo). */
export const czkToCents = (n: number): number => Math.round(Number(n) * 100);

/** Zpět z haléřů na Kč. */
export const centsToCzk = (cents: number): number => cents / 100;

/** Kanonický text pro předvyplnění formuláře (bez oddělovače tisíců, tečka). */
export function formatCzkInput(n: number | null | undefined): string {
  if (n == null || !Number.isFinite(Number(n))) return "";
  return (czkToCents(Number(n)) / 100).toFixed(2);
}

/**
 * Zobrazení ceny: celé číslo bez desetinné části (`1 500 Kč`), jinak vždy dvě
 * desetinná místa (`1 999,90 Kč`, `0,50 Kč`).
 */
export const formatCzk = (n: number): string => {
  const cents = czkToCents(n);
  const formatter = cents % 100 === 0 ? czkIntegerFormatter : czkDecimalFormatter;
  return `${formatter.format(cents / 100)} Kč`;
};
