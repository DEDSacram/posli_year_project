// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import {
  compressImage,
  jpegFileName,
  QUALITY_LADDER,
  shouldSkipCompression,
  targetDimensions,
  MAX_DIMENSION,
  MAX_OUTPUT_BYTES,
  SKIP_THRESHOLD_BYTES,
} from "./imageUtils";

const MB = 1024 * 1024;

function fakeFile(sizeBytes: number, name = "fotka.jpg", type = "image/jpeg"): File {
  return new File([new Uint8Array(sizeBytes)], name, { type });
}

function stubDecode(width: number, height: number) {
  const bitmap = { width, height, close: vi.fn() };
  const createBitmap = vi.fn(async () => bitmap);
  vi.stubGlobal("createImageBitmap", createBitmap);
  return { bitmap, createBitmap };
}

interface CanvasCall {
  quality: number;
  width: number;
  height: number;
}

/** Nahradí canvas ve jsdomu: toBlob vrací velikost v bajtech podle results (null = selhání encode). */
function mockCanvas(results: (quality: number, callIndex: number) => number | null) {
  const calls: CanvasCall[] = [];
  const canvas = {
    width: 0,
    height: 0,
    getContext: () => ({
      fillStyle: "",
      fillRect: () => undefined,
      imageSmoothingQuality: "",
      drawImage: () => undefined,
    }),
    toBlob: (callback: (blob: Blob | null) => void, _type: string, quality: number) => {
      const size = results(quality, calls.length);
      calls.push({ quality, width: canvas.width, height: canvas.height });
      callback(size === null ? null : new Blob([new Uint8Array(size)]));
    },
  };
  vi.spyOn(document, "createElement").mockReturnValue(canvas as unknown as HTMLCanvasElement);
  return { canvas, calls };
}

beforeEach(() => {
  vi.restoreAllMocks();
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("targetDimensions", () => {
  it("zmenší na max 2048 px delší strany a zachová poměr", () => {
    expect(targetDimensions(4000, 3000)).toEqual({ width: 2048, height: 1536 });
    expect(targetDimensions(3000, 4000)).toEqual({ width: 1536, height: 2048 });
  });

  it("menší obrázek nechá bez změny", () => {
    expect(targetDimensions(800, 600)).toEqual({ width: 800, height: 600 });
    expect(targetDimensions(MAX_DIMENSION, 1024)).toEqual({ width: MAX_DIMENSION, height: 1024 });
  });

  it("neplatné rozměry vrátí jako jsou", () => {
    expect(targetDimensions(0, 0)).toEqual({ width: 0, height: 0 });
    expect(targetDimensions(-5, 100)).toEqual({ width: -5, height: 100 });
  });
});

describe("shouldSkipCompression", () => {
  it("přeskočí malý soubor v limitu rozměrů", () => {
    expect(shouldSkipCompression(fakeFile(SKIP_THRESHOLD_BYTES), { width: MAX_DIMENSION, height: 1000 })).toBe(true);
    expect(shouldSkipCompression(fakeFile(10 * 1024), { width: 500, height: 500 })).toBe(true);
  });

  it("nepřeskočí velký soubor ani obrázek přesahující limit rozměrů", () => {
    expect(shouldSkipCompression(fakeFile(SKIP_THRESHOLD_BYTES + 1), { width: 500, height: 500 })).toBe(false);
    expect(shouldSkipCompression(fakeFile(10 * 1024), { width: 3000, height: 2000 })).toBe(false);
  });
});

describe("jpegFileName", () => {
  it("nahradí příponu za .jpg", () => {
    expect(jpegFileName("photo.jpeg")).toBe("photo.jpg");
    expect(jpegFileName("photo.png")).toBe("photo.jpg");
    expect(jpegFileName("fotky.webp")).toBe("fotky.jpg");
    expect(jpegFileName("seznam.fotek.raw")).toBe("seznam.fotek.jpg");
  });

  it("bez přípony přidá .jpg a prázdný název nahradí", () => {
    expect(jpegFileName("photo")).toBe("photo.jpg");
    expect(jpegFileName("")).toBe("fotka.jpg");
  });
});

describe("konstanty", () => {
  it("cíl komprese leží pod 5MB limitem backendu", () => {
    expect(MAX_OUTPUT_BYTES).toBeLessThan(5 * MB);
  });

  it("quality ladder klesá a kvality jsou platné", () => {
    for (let i = 1; i < QUALITY_LADDER.length; i++) {
      expect(QUALITY_LADDER[i]).toBeLessThan(QUALITY_LADDER[i - 1]);
    }
    for (const q of QUALITY_LADDER) {
      expect(q).toBeGreaterThan(0);
      expect(q).toBeLessThanOrEqual(1);
    }
  });
});

describe("compressImage", () => {
  it("selhání dekódování hlásí česky", async () => {
    vi.stubGlobal(
      "createImageBitmap",
      vi.fn(async () => {
        throw new Error("decoder error");
      }),
    );
    await expect(compressImage(fakeFile(2 * MB))).rejects.toThrow("Obrázek se nepodařilo načíst.");
  });

  it("malý soubor v limitu vrátí bez překódování", async () => {
    const { bitmap, createBitmap } = stubDecode(1000, 800);
    const createElement = vi.spyOn(document, "createElement");
    const file = fakeFile(500 * 1024);
    const result = await compressImage(file);
    expect(result).toBe(file);
    expect(createBitmap).toHaveBeenCalledWith(file, { imageOrientation: "from-image" });
    expect(createElement).not.toHaveBeenCalled();
    expect(bitmap.close).toHaveBeenCalled();
  });

  it("velkou fotku zmenší na 2048 px a vrátí JPEG", async () => {
    const { bitmap } = stubDecode(4000, 3000);
    const { canvas, calls } = mockCanvas((quality) => (quality === 0.82 ? 700 * 1024 : null));
    const result = await compressImage(fakeFile(8 * MB, "fotka.jpeg"));
    expect(result).toBeInstanceOf(File);
    expect(result.type).toBe("image/jpeg");
    expect(result.name).toBe("fotka.jpg");
    expect(result.size).toBe(700 * 1024);
    expect(calls).toEqual([{ quality: 0.82, width: 2048, height: 1536 }]);
    expect(canvas.width).toBe(2048);
    expect(bitmap.close).toHaveBeenCalled();
  });

  it("při přesahu 4 MB postupně snižuje kvalitu", async () => {
    stubDecode(4000, 3000);
    const { calls } = mockCanvas((quality) => {
      if (quality === 0.82) return 5 * MB;
      if (quality === 0.7) return Math.round(4.5 * MB);
      return 800 * 1024;
    });
    const result = await compressImage(fakeFile(8 * MB));
    expect(result.size).toBe(800 * 1024);
    expect(calls.map((c) => c.quality)).toEqual([0.82, 0.7, 0.6]);
  });

  it("když kvality nestačí, dále zmenšuje plátno", async () => {
    stubDecode(4000, 3000);
    const { calls } = mockCanvas((_q, i) => (i < 3 ? 5 * MB : 1 * MB));
    const result = await compressImage(fakeFile(8 * MB));
    expect(result.size).toBe(1 * MB);
    expect(calls).toHaveLength(4);
    // Druhé kolo už běží na zmenšeném plátně (2048 × 0,7; 1536 × 0,7).
    expect(calls[3]).toEqual({ quality: 0.82, width: 1434, height: 1075 });
  });

  it("kompletní selhání encode hlásí česky", async () => {
    stubDecode(4000, 3000);
    mockCanvas(() => null);
    await expect(compressImage(fakeFile(8 * MB))).rejects.toThrow("Obrázek se nepodařilo zpracovat.");
  });
});
