import type { ReactElement } from "react";
import { lensUploadUrl } from "./share";

/**
 * Připomínka Google Lens. Google nemá veřejné API pro nahrání lokální fotky,
 * takže odkaz jen otevře Lens v novém okně a uživatel tam fotku nahraje sám.
 */
export default function SmartFill(): ReactElement {
  return (
    <div className="border border-dashed border-gray-300 rounded-xl p-3 bg-gray-50/60 flex flex-col gap-2">
      <p className="text-sm font-semibold text-gray-700">Rychlé doplnění</p>
      <a
        href={lensUploadUrl()}
        target="_blank"
        rel="noreferrer"
        className="self-start border border-navy text-navy rounded px-3 py-1.5 text-sm font-semibold hover:bg-navy hover:text-white"
      >
        Hledat přes Google Lens
      </a>
      <p className="text-xs text-gray-400">
        Otevře se Google Lens v novém okně — nahrajte tam fotku a název nebo popis zkopírujte sem.
      </p>
    </div>
  );
}
