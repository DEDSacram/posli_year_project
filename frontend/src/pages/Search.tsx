import { useEffect, useRef, useState, type FormEvent, type ReactElement } from "react";
import { useSearchParams } from "react-router-dom";
import { api } from "../api";
import type { Listing } from "../types";
import ListingCard from "../components/ListingCard";
import { DistanceFilter } from "../components/widgets";
import { CATEGORIES, catLabel } from "../components/options";
import { useBuy, useContact, useQuickView } from "./Home";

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

const EMPTY_GEO: Geo = { lat: "", lon: "", radiusKm: "" };

/** Katalog s fulltextovým vyhledáváním, filtrem kategorie, ceny a polohy. */
export default function Search(): ReactElement {
  const [params, setParams] = useSearchParams();
  const [q, setQ] = useState(params.get("q") ?? "");
  const [category, setCategory] = useState(params.get("category") ?? "");
  const [minPrice, setMinPrice] = useState("");
  const [maxPrice, setMaxPrice] = useState("");
  const [sort, setSort] = useState("relevance");
  const [geo, setGeo] = useState<Geo>(EMPTY_GEO);
  const [items, setItems] = useState<Listing[]>([]);
  const [loading, setLoading] = useState(false);
  const [loadingMore, setLoadingMore] = useState(false);
  const [nextCursor, setNextCursor] = useState<string | null>(null);
  const [error, setError] = useState("");
  const buy = useBuy();
  const contact = useContact();
  const [setQuick, quickView] = useQuickView(contact);

  // Ostatní filtry žijí jen ve formuláři; běží přes ref, aby efekt na URL
  // parametry četl aktuální hodnoty bez přebíjení při každé změně filtru.
  const filtersRef = useRef({ minPrice, maxPrice, sort, geo });
  filtersRef.current = { minPrice, maxPrice, sort, geo };

  const runWith = async (
    qv: string,
    cat: string,
    cursor: string | null = null,
    append = false,
  ) => {
    const f = filtersRef.current;
    if (append) setLoadingMore(true);
    else {
      setLoading(true);
      setItems([]);
      setNextCursor(null);
    }
    setError("");
    try {
      const p = new URLSearchParams();
      if (qv.trim()) p.set("q", qv.trim());
      if (cat) p.set("category", cat);
      if (f.minPrice) p.set("minPrice", f.minPrice);
      if (f.maxPrice) p.set("maxPrice", f.maxPrice);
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
    } catch (e) {
      setError((e as Error).message);
    } finally {
      if (append) setLoadingMore(false);
      else setLoading(false);
    }
  };

  // URL parametry jsou zdroj pravdy pro dotaz + kategorii: změna z hlavičky
  // (i když už stránka hledání běží) přenastaví vstupy a spustí nové hledání.
  const qParam = params.get("q") ?? "";
  const catParam = params.get("category") ?? "";
  useEffect(() => {
    setQ(qParam);
    setCategory(catParam);
    void runWith(qParam, catParam);
    // filters přes ref — záměrně jen url klíče
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [qParam, catParam]);

  const submit = (e: FormEvent) => {
    e.preventDefault();
    const next: Record<string, string> = {};
    if (q.trim()) next.q = q.trim();
    if (category) next.category = category;
    // Stejné URL params efekt nespustí — při změně jen ostatních filtrů hledej rovnou.
    if (next.q === (qParam || undefined) && next.category === (catParam || undefined)) {
      void runWith(q.trim(), category);
    } else {
      setParams(next);
    }
  };

  return (
    <div className="container mx-auto px-4 lg:px-8 py-8">
      <form
        onSubmit={submit}
        className="bg-white border border-gray-200 rounded-lg p-4 flex flex-col gap-3 mb-8"
      >
        <div className="flex flex-wrap gap-2">
          <input
            value={q}
            onChange={(e) => setQ(e.target.value)}
            placeholder="Hledat…"
            aria-label="Hledat"
            className="flex-1 min-w-[200px] h-9 border border-gray-300 rounded px-3 text-sm"
          />
          <select
            value={category}
            onChange={(e) => setCategory(e.target.value)}
            aria-label="Kategorie"
            className="h-9 border border-gray-300 rounded px-2 text-sm"
          >
            <option value="">Vše</option>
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
              type="number"
              value={minPrice}
              onChange={(e) => setMinPrice(e.target.value)}
              className="w-24 h-9 border border-gray-300 rounded px-2 text-sm"
            />
            <span className="h-4" aria-hidden="true" />
          </label>
          <label className="text-sm flex flex-col gap-1">
            <span className="h-5 leading-5">Cena do</span>
            <input
              type="number"
              value={maxPrice}
              onChange={(e) => setMaxPrice(e.target.value)}
              className="w-24 h-9 border border-gray-300 rounded px-2 text-sm"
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

      {loading && <p className="text-gray-500">Hledám…</p>}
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
            onClick={() => void runWith(qParam, catParam, nextCursor, true)}
            disabled={loadingMore}
            className="bg-navy hover:bg-navydeep text-white rounded px-6 py-2 text-sm font-semibold disabled:opacity-50"
          >
            {loadingMore ? "Načítám…" : "Načíst další"}
          </button>
        </div>
      )}

      {!loading && !items.length && !error && (
        <p className="text-gray-500">
          Nic jsme nenašli.{" "}
          {category
            ? `Zkuste jiný dotaz nebo jinou kategorii než „${catLabel(category)}“.`
            : "Zkuste jiný dotaz nebo upravte filtry."}
        </p>
      )}
      {quickView}
    </div>
  );
}