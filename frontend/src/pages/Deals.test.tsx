// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import Deals from "./Deals";

const { withdrawTransaction } = vi.hoisted(() => ({ withdrawTransaction: vi.fn() }));
const overload = {
  asSeller: { reserved: 0, completed: 0, withdrawn: 0, revenueCzk: 0, ratingAverage: 0, ratingCount: 0 },
  asBuyer: { reserved: 0, completed: 1, withdrawn: 0, ratingAverage: 0, ratingCount: 0 },
};
const tx = {
  id: 55, listingId: 7, listingTitle: "Věc", buyerId: 1, sellerId: 2, priceCzk: 100,
  status: "completed", sellerType: "trader", completedAt: "2026-12-01T00:00:00Z",
  withdrawnAt: null, role: "buyer", hasReview: false,
};

vi.mock("../api", () => ({
  api: {
    myReservations: vi.fn(async () => ({ data: [], nextCursor: null })),
    myTransactions: vi.fn(async () => ({ data: [tx], nextCursor: null })),
    dealOverview: vi.fn(async () => overload),
    withdrawalRights: vi.fn(async () => ({
      applies: true, days: 14, completedAt: tx.completedAt,
      deadline: "2026-12-15T00:00:00Z", eligible: true, explanationCs: "důvod",
    })),
    withdrawTransaction,
  },
  fmtPrice: (n: number) => `${n} Kč`,
  fmtDateDay: () => "15. 12.",
}));

vi.mock("../auth", () => ({
  useAuth: () => ({ user: { id: 1 } }),
}));

vi.mock("../alerts", () => ({
  useAlerts: () => ({ refresh: vi.fn(async () => undefined) }),
}));

beforeEach(() => {
  withdrawTransaction.mockReset();
  withdrawTransaction.mockResolvedValue({ ...tx, status: "withdrawn" });
});

afterEach(() => cleanup());

async function renderDeals() {
  render(<MemoryRouter><Deals /></MemoryRouter>);
  return screen.findByRole("button", { name: /Odstoupit od smlouvy \(do/ });
}

describe("odstoupení od smlouvy", () => {
  it("zrušení v modalu neodstoupí (regrese prompt bugu)", async () => {
    const btn = await renderDeals();
    fireEvent.click(btn);

    fireEvent.click(await screen.findByRole("button", { name: "Zrušit" }));

    await waitFor(() => expect(screen.queryByRole("dialog")).toBeNull());
    expect(withdrawTransaction).not.toHaveBeenCalled();
  });

  it("potvrzení s důvodem zavolá API s důvodem", async () => {
    const btn = await renderDeals();
    fireEvent.click(btn);

    const reason = await screen.findByLabelText("Důvod (nepovinné)");
    fireEvent.change(reason, { target: { value: "vadné zboží" } });
    fireEvent.click(screen.getByRole("button", { name: "Odstoupit od smlouvy" }));

    await waitFor(() => expect(withdrawTransaction).toHaveBeenCalledWith(55, "vadné zboží"));
  });
});
