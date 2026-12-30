import { useEffect, useRef, useState, type ReactElement } from "react";
import { api } from "../api";
import { useAuth } from "../auth";

/** Banner o souborech cookie (výklad souhlasu GDPR). */
export default function ConsentBanner(): ReactElement | null {
  const { user } = useAuth();
  const [visible, setVisible] = useState(false);
  const barRef = useRef<HTMLDivElement>(null);

  useEffect(() => {
    if (!localStorage.getItem("bazar-consent")) setVisible(true);
    // Explicitní přepnutí cookies v účtu (pro tento prohlížeč) banner skryje.
    const sync = () => {
      if (localStorage.getItem("bazar-consent")) setVisible(false);
    };
    window.addEventListener("bazar-consent-changed", sync);
    return () => window.removeEventListener("bazar-consent-changed", sync);
  }, []);

  // Banner je fixní — rezervujeme pod ním místo, aby nezakrýval patičku ani obsah na konci stránky.
  useEffect(() => {
    if (!visible) return;
    const apply = () => {
      document.body.style.paddingBottom = `${(barRef.current?.offsetHeight ?? 0) + 16}px`;
    };
    apply();
    window.addEventListener("resize", apply);
    return () => {
      window.removeEventListener("resize", apply);
      document.body.style.paddingBottom = "";
    };
  }, [visible]);

  // Volba hosta se po přihlášení dosynchronizuje na backend (jednou za relaci).
  useEffect(() => {
    if (!user) return;
    const choice = localStorage.getItem("bazar-consent");
    if (!choice || sessionStorage.getItem("bazar-consent-synced")) return;
    sessionStorage.setItem("bazar-consent-synced", "1");
    void api.consent("cookies", choice === "granted").catch(() => {
      sessionStorage.removeItem("bazar-consent-synced");
    });
  }, [user]);

  const answer = async (granted: boolean) => {
    localStorage.setItem("bazar-consent", granted ? "granted" : "denied");
    setVisible(false);
    if (user) {
      try {
        await api.consent("cookies", granted);
      } catch {
        /* banner nesmí nikdy rozbít stránku */
      }
    }
  };

  if (!visible) return null;
  return (
    <div ref={barRef} className="fixed bottom-0 inset-x-0 z-50 bg-navydeep text-white px-4 py-3">
      <div className="container mx-auto flex flex-col md:flex-row items-center justify-between gap-3 text-sm">
        <p>
          Používáme soubory cookies pro základní funkčnost bazaru (přihlášení a zapamatování relace).
        </p>
        <div className="flex gap-2">
          <button
            onClick={() => void answer(true)}
            className="bg-white text-navydeep rounded px-4 py-1.5 font-semibold text-sm"
          >
            Souhlasím
          </button>
          <button
            onClick={() => void answer(false)}
            className="border border-white/60 rounded px-4 py-1.5 text-sm"
          >
            Odmítnout
          </button>
        </div>
      </div>
    </div>
  );
}