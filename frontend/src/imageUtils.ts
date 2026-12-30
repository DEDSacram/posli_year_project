/**
 * Automatické zmenšování fotek před nahráním na backend.
 *
 * Backend akceptuje JPEG/PNG/WebP do 5 MB, takže fotky z foťáků (12+ Mpx,
 * často 5+ MB) buď upload selže, nebo zbytečně zabírají přenos i místo.
 * Tato utilita obrázek v prohlížeči dekóduje, zmenší na MAX_DIMENSION px a
 * překóduje na JPEG — výsledek bývá řádově stovek kB. Server upload navíc
 * zkontroluje; „čistý" JPEG bez metadat v limitu 2048 px uloží bez
 * překódování, zbytek (PNG/WebP, EXIF, oversized) normalizuje.
 *
 * Bonus: createImageBitmap + canvas překódování zahodí EXIF/GPS metadata
 * ještě před odesláním a správně zohlední orientaci fotky.
 */

/** Maximální rozměr delší strany výstupního obrázku. */
export const MAX_DIMENSION = 2048;

/** Cílová velikost výstupu — rezerva vůči 5MB limitu backendu. */
export const MAX_OUTPUT_BYTES = 4 * 1024 * 1024;

/** Soubory do této velikosti (a pod MAX_DIMENSION) se nepřekódují — žádná ztráta kvality. */
export const SKIP_THRESHOLD_BYTES = 1024 * 1024;

/** Postupně snižovaná kvalita JPEG, když výsledek nepřesahuje MAX_OUTPUT_BYTES. */
export const QUALITY_LADDER = [0.82, 0.7, 0.6] as const;

/** Dole nohy dalšího zmenšování, když ani nejhorší kvalita nestačí. */
const MIN_DIMENSION = 512;
const DOWNSCALE_FACTOR = 0.7;

export interface ImageDimensions {
  width: number;
  height: number;
}

/** Cílové rozměry po zmenšení na maxDimension delší stranu; zachovává poměr, nezvětšuje. */
export function targetDimensions(
  width: number,
  height: number,
  maxDimension: number = MAX_DIMENSION,
): ImageDimensions {
  const longest = Math.max(width, height);
  if (width <= 0 || height <= 0 || longest <= maxDimension) return { width, height };
  const scale = maxDimension / longest;
  return {
    width: Math.max(1, Math.round(width * scale)),
    height: Math.max(1, Math.round(height * scale)),
  };
}

/** Malé soubory pod limitem se nepředělávají (žádná ztráta kvality, žádná zbytečná práce). */
export function shouldSkipCompression(file: File, dimensions: ImageDimensions): boolean {
  if (file.size > SKIP_THRESHOLD_BYTES) return false;
  return Math.max(dimensions.width, dimensions.height) <= MAX_DIMENSION;
}

/** Výstupní název: původní základ bez přípony, vždy .jpg. */
export function jpegFileName(name: string): string {
  const base = name.replace(/\.[^./\\]*$/, "").trim();
  return `${base || "fotka"}.jpg`;
}

function toJpegFile(originalName: string, blob: Blob): File {
  return new File([blob], jpegFileName(originalName), {
    type: "image/jpeg",
    lastModified: Date.now(),
  });
}

function paint(
  ctx: CanvasRenderingContext2D | OffscreenCanvasRenderingContext2D,
  bitmap: ImageBitmap,
  width: number,
  height: number,
): void {
  // Bílé pozadí — JPEG nemá transparentnost (PNG s alfa kanalí se překreslí bíle).
  ctx.fillStyle = "#ffffff";
  ctx.fillRect(0, 0, width, height);
  ctx.imageSmoothingQuality = "high";
  ctx.drawImage(bitmap, 0, 0, width, height);
}

function drawToCanvas(bitmap: ImageBitmap, width: number, height: number): HTMLCanvasElement | OffscreenCanvas {
  if (typeof OffscreenCanvas !== "undefined") {
    const canvas = new OffscreenCanvas(width, height);
    const ctx = canvas.getContext("2d");
    if (ctx) {
      paint(ctx, bitmap, width, height);
      return canvas;
    }
  }
  const canvas = document.createElement("canvas");
  canvas.width = width;
  canvas.height = height;
  const ctx = canvas.getContext("2d");
  if (!ctx) throw new Error("Prohlížeč nepodporuje kreslení obrázků.");
  paint(ctx, bitmap, width, height);
  return canvas;
}

function encodeJpeg(canvas: HTMLCanvasElement | OffscreenCanvas, quality: number): Promise<Blob | null> {
  if ("convertToBlob" in canvas) {
    return canvas.convertToBlob({ type: "image/jpeg", quality });
  }
  return new Promise((resolve) => {
    canvas.toBlob(resolve, "image/jpeg", quality);
  });
}

/** Další zmenšení, když ani celá škála kvalit (QUALITY_LADDER) nestačí; null = jsme dole (MIN_DIMENSION). */
function shrink(width: number, height: number): ImageDimensions | null {
  const longest = Math.max(width, height);
  if (longest <= MIN_DIMENSION) return null;
  const scale = Math.max(MIN_DIMENSION / longest, DOWNSCALE_FACTOR);
  return {
    width: Math.max(1, Math.round(width * scale)),
    height: Math.max(1, Math.round(height * scale)),
  };
}

/**
 * Zmenší fotku pro web: max MAX_DIMENSION px na delší straně, výstup JPEG
 * (cíl MAX_OUTPUT_BYTES, jinak kvalita dolů dle QUALITY_LADDER a event. další
 * zmenšení). Malé soubory (do SKIP_THRESHOLD_BYTES a pod limitem rozměrů)
 * vrací bez změny. Zahazuje EXIF/GPS a vpravuje orientaci z metadat.
 *
 * @throws Error s českou hláškou, pokud obrázek nelze dekódovat nebo zpracovat.
 */
export async function compressImage(file: File): Promise<File> {
  let bitmap: ImageBitmap;
  try {
    // "from-image" = otočit podle EXIF orientace; dekódované pixely už žádné
    // metadata neobsahují, na canvas se tak EXIF/GPS zahodí samo.
    bitmap = await createImageBitmap(file, { imageOrientation: "from-image" });
  } catch {
    throw new Error("Obrázek se nepodařilo načíst.");
  }
  try {
    if (shouldSkipCompression(file, { width: bitmap.width, height: bitmap.height })) {
      return file;
    }
    const target = targetDimensions(bitmap.width, bitmap.height);
    let { width, height } = target;
    let best: Blob | null = null;
    for (;;) {
      const canvas = drawToCanvas(bitmap, width, height);
      for (const quality of QUALITY_LADDER) {
        const blob = await encodeJpeg(canvas, quality);
        if (!blob || blob.size === 0) continue;
        if (!best || blob.size < best.size) best = blob;
        if (blob.size <= MAX_OUTPUT_BYTES) return toJpegFile(file.name, blob);
      }
      const next = shrink(width, height);
      if (!next) break;
      width = next.width;
      height = next.height;
    }
    // Patologický případ (reálné fotky z foťáku k tomu nikdy nedojdou): vrátíme
    // nejmenší výsledek, finální 5MB pojistku řeší až volající.
    if (!best) throw new Error("Obrázek se nepodařilo zpracovat.");
    return toJpegFile(file.name, best);
  } finally {
    bitmap.close();
  }
}
