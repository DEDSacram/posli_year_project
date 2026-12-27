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
      <Search
        beforeResults={
          recent.length ? (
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
          ) : null
        }
      />
    </div>
  );
}
