import { useCallback, useEffect, useState, type ReactElement } from "react";
import { api } from "../api";
import type { ConsentState } from "../types";

interface Purpose {
  code: string;
  label: string;
  description: string;
}

/** Stejné pořadí a kódy jako Android `Catalog.CONSENT_PURPOSES` a backend. */
const PURPOSES: Purpose[] = [
  { code: "marketing", label: "Marketing", description: "Souhlas se zasíláním obchodních sdělení." },
  { code: "cookies", label: "Cookies", description: "Souhlas s ukládáním cookies v prohlížeči." },
  { code: "analytics", label: "Analytika", description: "Souhlas s měřením návštěvnosti." },
  { code: "location", label: "Poloha", description: "Souhlas se zadáváním polohy u inzerátů." },
];

/**
 * Explicitní volba cookies v účtu platí pro tento prohlížeč — uloží se lokálně
 * a banner se skryje. Na novém zařízení se banner zeptá znovu (volba cookies je
 * vázaná na koncové zařízení, ne na účet).
 */
function syncCookieChoice(granted: boolean): void {
  try {
    localStorage.setItem("bazar-consent", granted ? "granted" : "denied");
    sessionStorage.setItem("bazar-consent-synced", "1");
    window.dispatchEvent(new Event("bazar-consent-changed"));
  } catch {
    /* úložiště může být nedostupné (privátní režim) — banner se pak zeptá znovu */
  }
}

/**
 * Nastavení souhlasů: jeden přepínač na účel, změna se ukládá hned.
 * UI zobrazuje jen aktuální stav; historii změn drží backend pro audit a GDPR export.
 */
export default function ConsentSettings(): ReactElement {
  const [state, setState] = useState<ConsentState | null>(null);
  const [loadError, setLoadError] = useState("");
  const [error, setError] = useState("");
  const [busy, setBusy] = useState<Record<string, boolean>>({});

  const load = useCallback(async () => {
    setLoadError("");
    try {
      // Backendový stav jen zobrazíme — nesmí předvyplnit místní volbu ani schovat
      // banner: souhlas s cookies je vázaný na tento prohlížeč/zařízení.
      setState(await api.consents());
    } catch (e) {
      setLoadError((e as Error).message || "Oprávnění se nepodařilo načíst.");
    }
  }, []);

  useEffect(() => {
    void load();
  }, [load]);

  const toggle = async (purpose: string, next: boolean) => {
    if (!state || busy[purpose]) return;
    setError("");
    const previous = state.current[purpose] ?? false;
    const hadPrevious = Object.prototype.hasOwnProperty.call(state.current, purpose);
    setBusy((b) => ({ ...b, [purpose]: true }));
    setState((s) => (s ? { ...s, current: { ...s.current, [purpose]: next } } : s));
    try {
      await api.consent(purpose, next);
    } catch (e) {
      setState((s) => {
        if (!s) return s;
        const current = { ...s.current };
        if (hadPrevious) current[purpose] = previous;
        else delete current[purpose];
        return { ...s, current };
      });
      setError((e as Error).message || "Uložení souhlasu selhalo.");
      setBusy((b) => ({ ...b, [purpose]: false }));
      return;
    }
    if (purpose === "cookies") syncCookieChoice(next);
    try {
      setState(await api.consents());
    } catch {
      /* uloženo je; optimistický stav stačí, přesný se načte při další návštěvě */
    }
    setBusy((b) => ({ ...b, [purpose]: false }));
  };

  if (!state) {
    if (loadError) {
      return (
        <div className="text-sm">
          <p className="text-red-700 mb-2">{loadError}</p>
          <button
            onClick={() => void load()}
            className="border border-navy text-navy rounded px-3 py-1.5 text-sm font-semibold"
          >
            Zkusit znovu
          </button>
        </div>
      );
    }
    return <p className="text-sm text-gray-500">Načítám oprávnění…</p>;
  }

  return (
    <div>
      <p className="text-xs text-gray-500 mb-3">
        Změnu provedete přepnutím; uloží se okamžitě a můžete ji kdykoliv vrátit.
        Volba cookies se vztahuje k tomuto zařízení; na novém zařízení se banner zeptá znovu.
      </p>
      <div className="flex flex-col gap-2">
        {PURPOSES.map((p) => {
          const recorded = Object.prototype.hasOwnProperty.call(state.current, p.code);
          const granted = state.current[p.code] ?? false;
          const status = !recorded ? "Zatím neuděleno" : granted ? "Povoleno" : "Zakázáno";
          const isBusy = !!busy[p.code];
          return (
            <div
              key={p.code}
              className="flex items-center justify-between gap-3 border border-gray-100 rounded-lg px-3 py-2.5"
            >
              <span className="min-w-0">
                <strong className="text-sm text-navydeep">{p.label}</strong>
                <span className="block text-xs text-gray-500">{p.description}</span>
                <span className="block text-xs text-gray-600 mt-0.5">{status}</span>
              </span>
              <label
                className="relative inline-flex shrink-0 cursor-pointer items-center"
                title={`${p.label} — ${granted ? "povoleno" : "zakázáno"}`}
              >
                <input
                  type="checkbox"
                  role="switch"
                  className="peer sr-only"
                  checked={granted}
                  disabled={isBusy}
                  aria-label={`${p.label} — povolit`}
                  onChange={(e) => void toggle(p.code, e.target.checked)}
                />
                <span
                  aria-hidden="true"
                  className="h-6 w-11 rounded-full bg-gray-300 transition-colors peer-checked:bg-green-600 peer-focus-visible:ring-2 peer-focus-visible:ring-navy peer-focus-visible:ring-offset-2 peer-disabled:opacity-50 after:absolute after:left-0.5 after:top-0.5 after:h-5 after:w-5 after:rounded-full after:bg-white after:shadow after:transition-transform peer-checked:after:translate-x-5"
                />
              </label>
            </div>
          );
        })}
      </div>
      {error && <p className="text-xs text-red-700 mt-2">{error}</p>}
    </div>
  );
}
