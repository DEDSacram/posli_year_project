import type { ReactElement } from "react";
import { lensUploadUrl } from "./share";

/**
 * Sbalitelná připomínka Google Lens. Google stránky Lens posílají
 * X-Frame-Options: SAMEORIGIN/DENY, takže je nelze vložit do iframe;
 * odkaz proto otevře Lens v novém okně s noopener/noreferrer.
 */
export default function SmartFill(): ReactElement {
  return (
    <details className="border border-dashed border-gray-300 rounded-xl p-3 bg-gray-50/60">
      <summary className="cursor-pointer text-sm font-semibold text-gray-700">
        Rychlé doplnění — Google Lens
      </summary>
      <div className="mt-2 flex flex-col gap-2">
        <a
          href={lensUploadUrl()}
          target="_blank"
          rel="noopener noreferrer"
          className="self-start border border-navy text-navy rounded px-3 py-1.5 text-sm font-semibold hover:bg-navy hover:text-white"
        >
          Hledat přes Google Lens
        </a>
        <p className="text-xs text-gray-400">
          Otevře se Google Lens v novém okně — nahrajte tam fotku a název nebo popis zkopírujte sem.
        </p>
      </div>
    </details>
  );
}
