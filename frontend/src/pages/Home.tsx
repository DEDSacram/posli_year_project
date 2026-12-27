import {
  useCallback, useEffect, useState, type FormEvent, type ReactElement,
} from "react";
import { Link, useNavigate } from "react-router-dom";
import { api } from "../api";
import { toastError } from "../components/toast";
import { useAuth } from "../auth";
import type { Listing } from "../types";
import ListingCard from "../components/ListingCard";
import QuickView from "../components/QuickView";
import { bustInterest } from "../components/interest";
import { readRecent } from "../components/recent";
import { CATEGORIES } from "../components/options";

export const INTEREST_TEMPLATE =
  "Dobrý den, mám o vaši nabídku zájem. Je ještě dostupná?";

export const reserveMessage = (item: Listing, txId: number): string =>
  `✅ Rezervuji „${item.title}“ za ${Number(item.priceCzk).toLocaleString("cs-CZ")} Kč ` +
  `(rezervace #${txId}). Domluvme si předání.`;

export const offerMessage = (item: Listing, price: number): string =>
  `💰 Nabízím ${Number(price).toLocaleString("cs-CZ")} Kč za „${item.title}“. Platí?`;

/**
 * „Koupit nyní“ — rezervuje inzerát a otevře chat s předvyplněnou zprávou,
 * aby prodejce hned věděl, o co jde.
 */
export function useBuy(): (item: Listing) => Promise<void> {
  const { user } = useAuth();
  const nav = useNavigate();

  return useCallback(
    async (item: Listing) => {
      if (!user) {
        nav("/prihlaseni");
        return;
      }
      try {
        const tx = await api.reserve(item.id);
        const conv = await api.conversation(item.id);
        bustInterest(item.id);
        try {
          await api.sendMessage(conv.id, reserveMessage(item, tx.id));
        } catch {
          /* rezervace platí i bez zprávy */
        }
        nav(`/chat/${conv.id}`);
      } catch (e) {
        toastError(e);
      }
    },
    [user, nav],
  );
}

/** Rychlá reakce — jedním klikem otevře konverzaci s předvyplněnou zprávou zájmu. */
export function useContact(): (item: Listing) => Promise<void> {
  const { user } = useAuth();
  const nav = useNavigate();

  return useCallback(
    async (item: Listing) => {
      if (!user) {
        nav("/prihlaseni");
        return;
      }
      try {
        const conv = await api.conversation(item.id);
        bustInterest(item.id);
        try {
          await api.sendMessage(conv.id, INTEREST_TEMPLATE);
        } catch {
          /* konverzace existuje — stačí ji otevřít */
        }
        nav(`/chat/${conv.id}`);
      } catch (e) {
        toastError(e);
      }
    },
    [user, nav],
  );
}

export type QuickViewHandle = [(item: Listing) => void, ReactElement | null];

/** Rychlý náhled bez odchodu z feedu (sdílený stav pro Home + Hledat + Oblíbené). */
export function useQuickView(contact?: (item: Listing) => Promise<void>): QuickViewHandle {
  const [quick, setQuick] = useState<Listing | null>(null);
  const buy = useBuy();
  const fallbackContact = useContact();
  const contactFn = contact ?? fallbackContact;

  const view = quick ? (
    <QuickView
      item={quick}
      onClose={() => setQuick(null)}
      onBuy={(it) => {
        setQuick(null);
        void buy(it);
      }}
      onContact={(it) => {
        setQuick(null);
        void contactFn(it);
      }}
    />
  ) : null;

  return [setQuick, view];
}

export default function Home(): ReactElement {
  const nav = useNavigate();
  const [query, setQuery] = useState("");
  const [items, setItems] = useState<Listing[]>([]);
  const [cursor, setCursor] = useState<number | null>(null);
  const [loading, setLoading] = useState(true);
  const [error, setError] = useState("");
  const [recent, setRecent] = useState<Listing[]>([]);
  const buy = useBuy();
  const contact = useContact();
  const [setQuick, quickView] = useQuickView(contact);

  const submitSearch = (e: FormEvent) => {
    e.preventDefault();
    const term = query.trim();
    nav(term ? `/hledat?q=${encodeURIComponent(term)}` : "/hledat");
  };

  const load = useCallback(async (from: number | null) => {
    setLoading(true);
    setError("");
    try {
      const page = await api.feed(from, 12);
      setItems((prev) => (from ? [...prev, ...(page.data ?? [])] : (page.data ?? [])));
      setCursor(page.nextCursor ? Number(page.nextCursor) : null);
    } catch {
      setError("Nepodařilo se načíst inzeráty.");
    } finally {
      setLoading(false);
    }
  }, []);

  useEffect(() => {
    void load(null);
  }, [load]);

  useEffect(() => {
    // Naposledy zobrazené (jen toto zařízení) — dotáhneme nadpisy.
    const ids = readRecent();
    if (!ids.length) return;
    void Promise.all(ids.map((id) => api.listing(id).catch(() => null)))
      .then((rows) => setRecent(rows.filter((r): r is Listing => r !== null)));
  }, []);

  return (
    <div className="container mx-auto px-4 lg:px-8 py-8">
      <section className="mb-10 rounded-2xl border border-gray-200 bg-white px-5 py-7 sm:px-8 sm:py-9">
        <p className="text-xs font-bold uppercase tracking-[0.18em] text-brand">Second hand bazar</p>
        <h1 className="mt-2 max-w-2xl text-3xl font-bold leading-tight text-navydeep sm:text-4xl">
          Dobré věci mají druhý život
        </h1>
        <p className="mt-3 max-w-2xl text-base leading-relaxed text-gray-600 sm:text-lg">
          Kupte a prodejte použité zboží přímo mezi lidmi — bez prostředníka. Domluvte se
          v chatu, rezervujte jedním klikem a hlídejte si ceny v oblíbených.
        </p>
        <form onSubmit={submitSearch} className="mt-6 flex max-w-2xl flex-col gap-2 sm:flex-row">
          <div className="relative flex-1">
            <div className="pointer-events-none absolute inset-y-0 left-0 flex items-center pl-3.5 text-gray-400">
              <svg width="18" height="18" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="2">
                <circle cx="11" cy="11" r="8" />
                <line x1="21" y1="21" x2="16.65" y2="16.65" />
              </svg>
            </div>
            <input
              value={query}
              onChange={(e) => setQuery(e.target.value)}
              placeholder="Co hledáte? Např. kolo, notebook, židle…"
              aria-label="Hledat inzeráty"
              className="h-12 w-full rounded-lg border border-gray-300 bg-white pl-10 pr-4 text-base focus:border-navy focus:outline-none focus:ring-2 focus:ring-navy/20"
            />
          </div>
          <button
            type="submit"
            className="h-12 shrink-0 rounded-lg bg-brand px-6 text-base font-semibold text-white shadow-sm hover:bg-branddark"
          >
            Hledat
          </button>
        </form>
        <div className="mt-4 flex flex-wrap items-center gap-2">
          <span className="text-xs font-semibold uppercase tracking-wider text-gray-400">
            Kategorie:
          </span>
          {CATEGORIES.map(([value, label]) => (
            <Link
              key={value}
              to={`/hledat?category=${value}`}
              className="rounded-full border border-gray-200 bg-cream px-3 py-1 text-sm text-gray-700 hover:border-navy hover:text-navy"
            >
              {label}
            </Link>
          ))}
        </div>
      </section>

      {!!recent.length && (
        <div className="mb-8">
          <h2 className="text-sm font-semibold text-gray-500 mb-2">Naposledy zobrazené</h2>
          <div className="flex gap-2 overflow-x-auto pb-1">
            {recent.map((r) => (
              <Link
                key={r.id}
                to={`/inzerat/${r.id}`}
                className="shrink-0 max-w-[220px] truncate bg-white border border-gray-200 rounded-full px-3 py-1.5 text-sm hover:border-navy"
              >
                {r.title}
              </Link>
            ))}
          </div>
        </div>
      )}

      <div className="mb-4 flex flex-wrap items-end justify-between gap-2">
        <h2 className="text-xl font-bold text-navydeep">Nejnovější inzeráty</h2>
        <Link to="/hledat" className="text-sm font-semibold text-navy hover:underline">
          Procházet vše →
        </Link>
      </div>
      {error && <p className="text-brand mb-4">{error}</p>}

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

      {loading && <p className="mt-8 text-gray-500">Načítám…</p>}

      {!loading && cursor !== null && (
        <div className="mt-8 text-center">
          <button
            onClick={() => void load(cursor)}
            className="bg-navy hover:bg-navydeep text-white rounded px-6 py-2 text-sm font-semibold"
          >
            Načíst další
          </button>
        </div>
      )}

      {!loading && !items.length && !error && (
        <p className="text-gray-500">Zatím tu nejsou žádné inzeráty.</p>
      )}
      {quickView}
    </div>
  );
}