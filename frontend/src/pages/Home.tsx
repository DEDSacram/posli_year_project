import { useEffect, useState, type ReactElement } from "react";
import { Link } from "react-router-dom";
import { api } from "../api";
import type { Listing } from "../types";
import { readRecent } from "../components/recent";
import Search from "./Search";

export default function Home(): ReactElement {
  const [recent, setRecent] = useState<Listing[]>([]);

  useEffect(() => {
    // Naposledy zobrazené (jen toto zařízení) — dotáhneme nadpisy.
    const ids = readRecent();
    if (!ids.length) return;
    void Promise.all(ids.map((id) => api.listing(id).catch(() => null)))
      .then((rows) => setRecent(rows.filter((r): r is Listing => r !== null)));
  }, []);

  return (
    <div className="container mx-auto px-4 lg:px-8 py-8">
      <section className="mb-8 rounded-2xl border border-gray-200 bg-white px-5 py-7 sm:px-8 sm:py-9">
        <p className="text-xs font-bold uppercase tracking-[0.18em] text-brand">Second hand bazar</p>
        <h1 className="mt-2 max-w-2xl text-3xl font-bold leading-tight text-navydeep sm:text-4xl">
          Dobré věci mají druhý život
        </h1>
        <p className="mt-3 max-w-2xl text-base leading-relaxed text-gray-600 sm:text-lg">
          Kupte a prodejte použité zboží přímo mezi lidmi — bez prostředníka. Domluvte se
          v chatu, rezervujte jedním klikem a hlídejte si ceny v oblíbených.
        </p>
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

      <Search />
    </div>
  );
}
