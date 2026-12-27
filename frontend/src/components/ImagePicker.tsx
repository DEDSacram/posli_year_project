import { useRef, useState, type DragEvent, type ReactElement } from "react";
import { toast } from "./toast";
import { compressImage } from "../imageUtils";

/** Fotka čekající na nahrání — pořadí v poli je pořadí nahrávání na backend. */
export interface PendingImage {
  key: string;
  file: File;
  url: string;
}

export const MAX_PHOTOS = 10;
const MAX_SIZE = 5 * 1024 * 1024;
/** Horní strop pro vstup — nad touto velikostí se fotka dekódováním předělat nedá rozumně. */
const MAX_INPUT_SIZE = 25 * 1024 * 1024;
const ALLOWED = ["image/jpeg", "image/png", "image/webp"];

let uid = 0;

/**
 * Validace při výběru/vložení — typ souboru a rozumný strop velikosti.
 * Velikost 5 MB se posuzuje až PO automatické kompresi (compressImage),
 * velké fotky tedy není potřeba odmítat.
 */
export function imageFileError(f: File): string {
  if (!ALLOWED.includes(f.type)) return `"${f.name}": povolen je pouze JPEG, PNG nebo WebP.`;
  if (f.size > MAX_INPUT_SIZE) return `"${f.name}": soubor je příliš velký i pro automatické zmenšení (max 25 MB).`;
  return "";
}

/**
 * Sdílený výběr fotek: náhledy, změna pořadí (← →), mazání.
 * Fotky se před zařazením automaticky zmenšují (compressImage) — postupně,
 * ať se nepřetěžuje paměť. První fotka je hlavní (`sortOrder = 0` na backendu).
 */
export default function ImagePicker({
  items,
  onChange,
}: {
  items: PendingImage[];
  onChange: (next: PendingImage[]) => void;
}): ReactElement {
  const inputRef = useRef<HTMLInputElement>(null);
  const itemsRef = useRef(items);
  itemsRef.current = items;
  const [busy, setBusy] = useState(false);
  const busyCount = useRef(0);

  const add = (list: File[]) => {
    const errors: string[] = [];
    const accepted: File[] = [];
    let count = itemsRef.current.length;
    for (const f of list) {
      const e = imageFileError(f);
      if (e) {
        errors.push(e);
        continue;
      }
      if (count >= MAX_PHOTOS) {
        errors.push(`Lze přidat nejvýš ${MAX_PHOTOS} fotek.`);
        break;
      }
      count++;
      accepted.push(f);
    }
    if (errors.length) toast(errors.join("\n"), "error");
    if (inputRef.current) inputRef.current.value = "";
    if (accepted.length) void process(accepted);
  };

  /** Komprimace vybraných souborů jeden po druhém; hotové fotky přibývají postupně. */
  const process = async (files: File[]) => {
    busyCount.current += files.length;
    setBusy(true);
    const errors: string[] = [];
    try {
      for (const f of files) {
        let file: File;
        try {
          file = await compressImage(f);
        } catch (err) {
          errors.push(`"${f.name}": ${err instanceof Error ? err.message : "obrázek se nepodařilo zpracovat."}`);
          continue;
        }
        // Pojistka po kompresi — compressImage cílí na 4 MB, 5 MB je limit backendu.
        if (file.size > MAX_SIZE) {
          errors.push(`"${f.name}": soubor je i po automatickém zmenšení větší než 5 MB.`);
          continue;
        }
        if (itemsRef.current.length >= MAX_PHOTOS) {
          errors.push(`Lze přidat nejvýš ${MAX_PHOTOS} fotek.`);
          break;
        }
        const next = [
          ...itemsRef.current,
          { key: `${Date.now()}-${uid++}`, file, url: URL.createObjectURL(file) },
        ];
        itemsRef.current = next;
        onChange(next);
      }
    } finally {
      busyCount.current -= files.length;
      setBusy(busyCount.current > 0);
      if (errors.length) toast(errors.join("\n"), "error");
    }
  };

  const removeAt = (i: number) => {
    URL.revokeObjectURL(items[i].url);
    onChange(items.filter((_, j) => j !== i));
  };

  const move = (i: number, dir: -1 | 1) => {
    const j = i + dir;
    if (j < 0 || j >= items.length) return;
    const next = [...items];
    [next[i], next[j]] = [next[j], next[i]];
    onChange(next);
  };

  /** Vložení ze schránky (Ctrl+V / snímek obrazovky) — stejná validace jako výběr souborů. */
  const paste = (e: React.ClipboardEvent) => {
    const files = [...(e.clipboardData?.files ?? [])].filter((f) => f.type.startsWith("image/"));
    if (files.length) {
      e.preventDefault();
      add(files);
    }
  };

  const drop = (e: DragEvent) => {
    e.preventDefault();
    const files = [...(e.dataTransfer?.files ?? [])].filter((f) => f.type.startsWith("image/"));
    if (files.length) add(files);
  };

  return (
    <div onPaste={paste} onDragOver={(e) => e.preventDefault()} onDrop={drop}>
      <p className="text-sm font-medium text-gray-700 mb-2">
        Fotky{" "}
        {items.length > 0 && (
          <span className="font-normal text-gray-500">
            ({items.length}/{MAX_PHOTOS}, první je hlavní)
          </span>
        )}
      </p>
      <div className="flex gap-2 flex-wrap">
        {items.map((it, i) => (
          <div key={it.key} className="relative w-24">
            <div
              className={`aspect-square rounded-lg overflow-hidden border-2 ${
                i === 0 ? "border-brand" : "border-gray-300"
              }`}
            >
              <img src={it.url} alt={`Fotka ${i + 1}`} className="w-full h-full object-cover" />
            </div>
            {i === 0 && (
              <span className="absolute top-1 left-1 bg-brand text-white text-[10px] font-bold rounded px-1.5 py-0.5">
                HLAVNÍ
              </span>
            )}
            <button
              type="button"
              onClick={() => removeAt(i)}
              aria-label={`Odebrat fotku ${i + 1}`}
              className="absolute top-1 right-1 bg-black/60 hover:bg-brand text-white text-xs rounded-full w-5 h-5 flex items-center justify-center"
            >
              ✕
            </button>
            <div className="flex gap-1 mt-1">
              <button
                type="button"
                onClick={() => move(i, -1)}
                disabled={i === 0}
                aria-label="Přesunout doleva"
                className="flex-1 border border-gray-300 rounded text-xs py-0.5 disabled:opacity-30 hover:bg-gray-100"
              >
                ←
              </button>
              <button
                type="button"
                onClick={() => move(i, 1)}
                disabled={i === items.length - 1}
                aria-label="Přesunout doprava"
                className="flex-1 border border-gray-300 rounded text-xs py-0.5 disabled:opacity-30 hover:bg-gray-100"
              >
                →
              </button>
            </div>
          </div>
        ))}
        {items.length < MAX_PHOTOS && (
          <div className="w-24">
            <button
              type="button"
              onClick={() => inputRef.current?.click()}
              aria-busy={busy || undefined}
              className="w-full aspect-square rounded-lg border-2 border-dashed border-gray-300 hover:border-navy text-gray-400 hover:text-navy flex flex-col items-center justify-center gap-1 text-xs font-medium"
            >
              {busy ? (
                <>
                  <span
                    aria-hidden="true"
                    className="w-5 h-5 border-2 border-gray-300 border-t-navy rounded-full animate-spin"
                  />
                  Zpracovávám…
                </>
              ) : (
                <>
                  <span className="text-2xl leading-none">+</span>
                  Přidat fotky
                </>
              )}
            </button>
            {/* Stejná výška jako řádek šipek pod fotkou — dlaždice pak lícují. */}
            <div className="mt-1 h-[22px]" aria-hidden="true" />
          </div>
        )}
      </div>
      <input
        ref={inputRef}
        type="file"
        accept="image/jpeg,image/png,image/webp"
        multiple
        onChange={(e) => add([...(e.target.files ?? [])])}
        className="hidden"
      />
      <p className="text-gray-400 text-xs mt-1">
        JPEG / PNG / WebP — fotky se automaticky zmenší pro web (max 2048 px). Pořadí změníte šipkami.
        Jde i přetáhnout nebo vložit ze schránky (Ctrl+V).
      </p>
    </div>
  );
}