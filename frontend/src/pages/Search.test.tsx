// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes, useSearchParams } from "react-router-dom";
import { afterEach, describe, expect, it, vi } from "vitest";
import Search from "./Search";

const { searchListings } = vi.hoisted(() => ({
  searchListings: vi.fn(async (_p: URLSearchParams): Promise<{ data: unknown[]; nextCursor: string | null }> => ({ data: [], nextCursor: null })),
}));

vi.mock("../api", () => ({
  api: {
    searchListings,
    myLocation: vi.fn(async () => ({ hasProfile: false, city: null, postalCode: null, country: null })),
    zipToCoords: vi.fn(async () => ({ lat: 0, lon: 0 })),
    reverseGeocode: vi.fn(async () => ({})),
  },
  fmtPrice: (n: number) => `${n} Kč`,
  fmtDateDay: () => "",
  imageUrl: () => "",
  fetchListingImageUrl: vi.fn(async () => ""),
}));

vi.mock("./Home", () => ({
  useBuy: () => vi.fn(),
  useContact: () => vi.fn(),
  useQuickView: () => [vi.fn(), null],
}));

vi.mock("../components/ListingCard", () => ({ default: () => null }));

function HeaderHarness() {
  const [, setSp] = useSearchParams();
  return (
    <>
      <Search />
      <button onClick={() => setSp({ q: "druhy" })}>simulovat hledani z hlavicky</button>
    </>
  );
}

afterEach(() => {
  cleanup();
  searchListings.mockClear();
});

describe("Search URL parametry", () => {
  it("hledání z hlavičky znovu spustí dotaz, i když je stránka už namountovaná", async () => {
    render(
      <MemoryRouter initialEntries={["/hledat?q=prvni"]}>
        <Routes>
          <Route path="/hledat" element={<HeaderHarness />} />
        </Routes>
      </MemoryRouter>,
    );

    await waitFor(() =>
      expect(searchListings.mock.calls.some(([p]) => (p as URLSearchParams).get("q") === "prvni")).toBe(true),
    );

    fireEvent.click(screen.getByRole("button", { name: "simulovat hledani z hlavicky" }));

    await waitFor(() =>
      expect(searchListings.mock.calls.some(([p]) => (p as URLSearchParams).get("q") === "druhy")).toBe(true),
    );
    // vstup v hlavičce stránky se synchronizoval
    expect((screen.getByLabelText("Hledat") as HTMLInputElement).value).toBe("druhy");
  });

  it("výsledky přes 24 položek načte tlačítkem Načíst další s kurzorem", async () => {
    searchListings.mockImplementation(async (p: URLSearchParams) =>
      p.get("cursor")
        ? { data: [], nextCursor: null }
        : { data: [], nextCursor: "42" },
    );
    render(
      <MemoryRouter initialEntries={["/hledat?q=test"]}>
        <Routes>
          <Route path="/hledat" element={<Search />} />
        </Routes>
      </MemoryRouter>,
    );
    const more = await screen.findByRole("button", { name: "Načíst další" });
    fireEvent.click(more);
    await waitFor(() =>
      expect(searchListings.mock.calls.some(([p]) => (p as URLSearchParams).get("cursor") === "42")).toBe(true),
    );
    searchListings.mockImplementation(async () => ({ data: [], nextCursor: null }));
  });
});
