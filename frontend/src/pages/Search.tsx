import { useEffect, useState, type FormEvent, type ReactElement, type ReactNode } from "react";
import { useSearchParams } from "react-router-dom";
import { api } from "../api";
import { normalizeCzkInput, parseCzkInput } from "../money";
import { vOptionalPrice } from "../components/validation";
import type { Listing } from "../types";
import ListingCard from "../components/ListingCard";
import { DistanceFilter } from "../components/widgets";
import { CATEGORIES, catLabel } from "../components/options";
import { useBuy, useContact, useQuickView } from "../components/listingActions";

const SORTS: ReadonlyArray<readonly [string, string]> = [
  ["relevance", "Relevance"],
  ["newest", "Nejnovější"],
  ["priceAsc", "Nejlevnější"],
  ["priceDesc", "Nejdražší"],
];

interface Geo {
  lat: string;
  lon: string;
  radiusKm: string;
}

interface Criteria {
  q: string;
  category: string;
  minPrice: string;
  maxPrice: string;
  sort: string;
  geo: Geo;
}

const EMPTY_GEO: Geo = { lat: "", lon: "", radiusKm: "" };
const DEFAULT_CRITERIA: Criteria = {
  q: "",
  category: "",
  minPrice: "",
  maxPrice: "",
  sort: "relevance",
  geo: EMPTY_GEO,
};

/** Fulltextové vyhledávání, filtr kategorie, ceny a polohy a výsledky — součást úvodní stránky. */
export default function Search({ beforeResults }: { beforeResults?: ReactNode }): ReactElement {
  const [params, setParams] = useSearchParams();
  const [q, setQ] = useState(params.get("q") ?? "");
  const [category, setCategory] = useState(params.get("category") ?? "");
  const [minPrice, setMinPrice] = useState("");
  const [maxPrice, setMaxPrice] = useState("");
  const [sort, setSort] = useState("relevance");
  const [geo, setGeo] = useState<Geo>(EMPTY_GEO);
  const [applied, setApplied] = useState<Criteria>(DEFAULT_CRITERIA);
  const [runKey, setRunKey] = useState(0);
  const [items, setItems] = useState<Listing[]>([]);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [error, setError] = useState("");
  const buy = useBuy();
  const contact = useContact();
  const [setQuick, quickView] = useQuickView(contact);

  const runWith = async (
    f: Criteria,
    cursor: string | null = null,
    append = false,
  ) => {
    if (append) setLoadingMore(true);
    else {
      setLoading(true);
      setItems([]);
      setNextCursor(null);
    }
    setError("");
    try {
      const p = new URLSearchParams();
      const qv = f.q.trim();
      if (qv) p.set("q", qv);
      if (f.category) p.set("category", f.category);
      const min = f.minPrice.trim() ? normalizeCzkInput(f.minPrice) : null;
      const max = f.maxPrice.trim() ? normalizeCzkInput(f.maxPrice) : null;
      if (min) p.set("minPrice", min);
      if (max) p.set("maxPrice", max);
      if (f.sort) p.set("sort", f.sort);
      if (f.geo.lat && f.geo.lon) {
        p.set("lat", f.geo.lat);
        p.set("lon", f.geo.lon);
        p.set("radiusKm", f.geo.radiusKm || "25");
      }
      if (cursor) p.set("cursor", cursor);
      p.set("limit", "24");
      const page = await api.searchListings(p);
      setItems((prev) => (append ? [...prev, ...(page.data ?? [])] : (page.data ?? [])));
      setNextCursor(page.nextCursor ?? null);
      if (!append) setApplied(f);
    } catch (e) {
      setError((e as Error).message);
    } finally {
      if (append) setLoadingMore(false);
      else setLoading(false);
    }
  };

  // URL parametry jsou zdroj pravdy pro dotaz + kategorii (sdílené odkazy / zpět v prohlížeči).
  const qParam = params.get("q") ?? "";
  const catParam = params.get("category") ?? "";
  useEffect(() => {
    setQ(qParam);
    setCategory(catParam);
    void runWith({ q: qParam, category: catParam, minPrice, maxPrice, sort, geo });
    // ostatní filtry jsou jen ve formuláři — efekt má běžet jen při změně URL / vyčištění
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [qParam, catParam, runKey]);

  const submit = (e: FormEvent) => {
    e.preventDefault();
    const minErr = vOptionalPrice(minPrice);
    if (minErr) {
      setError(`Cena od: ${minErr}`);
      return;
    }
    const maxErr = vOptionalPrice(maxPrice);
    if (maxErr) {
      setError(`Cena do: ${maxErr}`);
      return;
    }
    const minN = parseCzkInput(minPrice);
    const maxN = parseCzkInput(maxPrice);
    if (minN != null && maxN != null && minN > maxN) {
      setError("Cena od nesmí být vyšší než cena do.");
      return;
    }
    const next: Record<string, string> = {};
    if (q.trim()) next.q = q.trim();
    if (category) next.category = category;
    // Stejné URL params efekt nespustí — při změně jen ostatních filtrů hledej rovnou.
    if (next.q === (qParam || undefined) && next.category === (catParam || undefined)) {
      void runWith({ q: q.trim(), category, minPrice, maxPrice, sort, geo });
    } else {
      setParams(next);
    }
  };

  const clearFilters = () => {
    setQ("");
    setCategory("");
    setMinPrice("");
    setMaxPrice("");
    setSort("relevance");
    setGeo(EMPTY_GEO);
    if (qParam || catParam) setParams({});
    else setRunKey((k) => k + 1);
  };

  const searching = !!(
    applied.q.trim() ||
    applied.category ||
    applied.minPrice ||
    applied.maxPrice ||
    applied.sort !== "relevance" ||
    applied.geo.lat
  );

  return (
    <div>
      <form
        onSubmit={submit}
        className="bg-white border border-gray-200 rounded-lg p-4 flex flex-col gap-3 mb-8"
      >
        <div className="flex flex-wrap gap-2">
          <input
            value={q}
            onChange={(e) => setQ(e.target.value)}
            placeholder="Co hledáte? Např. kolo, notebook, židle…"
            aria-label="Hledat"
            className="flex-1 min-w-[200px] h-9 border border-gray-300 rounded px-3 text-sm"
          />
          <select
            value={category}
            onChange={(e) => setCategory(e.target.value)}
            aria-label="Kategorie"
            className="h-9 border border-gray-300 rounded px-2 text-sm"
          >
            <option value="">Všechny kategorie</option>
            {CATEGORIES.map(([v, l]) => (
              <option key={v} value={v}>
                {l}
              </option>
            ))}
          </select>
          <select
            value={sort}
            onChange={(e) => setSort(e.target.value)}
            aria-label="Řazení"
            className="h-9 border border-gray-300 rounded px-2 text-sm"
          >
            {SORTS.map(([v, l]) => (
              <option key={v} value={v}>
                {l}
              </option>
            ))}
          </select>
        </div>
        {/* Každý sloupec má stejnou stavbu [popisek h-5][ovládání h-9][rezerva h-4],
            takže vstupy i tlačítka lícují na řádku bez ohledu na chybovou hlášku filtru. */}
        <div className="flex flex-wrap gap-2 items-end">
          <label className="text-sm flex flex-col gap-1">
            <span className="h-5 leading-5">Cena od</span>
            <input
              type="text"
              inputMode="decimal"
              value={minPrice}
              onChange={(e) => setMinPrice(e.target.value)}
              placeholder="např. 100,50"
              className="w-28 h-9 border border-gray-300 rounded px-2 text-sm"
            />
            <span className="h-4" aria-hidden="true" />
          </label>
          <label className="text-sm flex flex-col gap-1">
            <span className="h-5 leading-5">Cena do</span>
            <input
              type="text"
              inputMode="decimal"
              value={maxPrice}
              onChange={(e) => setMaxPrice(e.target.value)}
              placeholder="např. 2500"
              className="w-28 h-9 border border-gray-300 rounded px-2 text-sm"
            />
            <span className="h-4" aria-hidden="true" />
          </label>
          <DistanceFilter value={geo} onChange={setGeo} />
          <div className="flex flex-col gap-1">
            <span className="h-5" aria-hidden="true" />
            <button className="h-9 inline-flex items-center justify-center bg-brand hover:bg-branddark text-white rounded px-5 text-sm font-semibold">
              Hledat
            </button>
            <span className="h-4" aria-hidden="true" />
          </div>
        </div>
      </form>

      {beforeResults}

      <div className="mb-4 flex flex-wrap items-end justify-between gap-2">
        <h2 className="text-xl font-bold text-navydeep">
          {searching ? "Výsledky hledání" : "Nejnovější inzeráty"}
        </h2>
        {searching && (
          <button
            type="button"
            onClick={clearFilters}
            className="text-sm font-semibold text-navy hover:underline"
          >
            Zrušit filtry
          </button>
        )}
      </div>

      {loading && <p className="text-gray-500">{searching ? "Hledám…" : "Načítám…"}</p>}
      {error && <p className="text-brand text-sm">{error}</p>}

      <div className="grid grid-cols-1 md:grid-cols-2 lg:grid-cols-3 gap-x-8 gap-y-12">
        {items.map((it) => (
          <ListingCard
            key={it.id}
            item={it}
            onBuy={(i) => void buy(i)}
            onContact={(i) => void contact(i)}
            onQuick={setQuick}
          />
        ))}
      </div>

      {!loading && nextCursor && (
        <div className="mt-8 text-center">
          <button
            onClick={() => void runWith(applied, nextCursor, true)}
            disabled={loadingMore}
            className="bg-navy hover:bg-navydeep text-white rounded px-6 py-2 text-sm font-semibold disabled:opacity-50"
          >
            {loadingMore ? "Načítám…" : "Načíst další"}
          </button>
        </div>
      )}

      {!loading && !items.length && !error && (
        <p className="text-gray-500">
          {searching ? (
            <>
              Nic jsme nenašli.{" "}
              {applied.category
                ? `Zkuste jiný dotaz nebo jinou kategorii než „${catLabel(applied.category)}“.`
                : "Zkuste jiný dotaz nebo upravte filtry."}
            </>
          ) : (
            "Zatím tu nejsou žádné inzeráty."
          )}
        </p>
      )}
      {quickView}
    </div>
  );
}
