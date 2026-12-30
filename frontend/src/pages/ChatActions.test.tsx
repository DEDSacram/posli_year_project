// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ConversationDetail, ReservationSummary } from "../types";

const mocks = vi.hoisted(() => ({
  conversationDetail: vi.fn(),
  conversationSummary: vi.fn(),
  messages: vi.fn(),
  completeReservation: vi.fn(),
  cancelReservation: vi.fn(),
  confirmReservation: vi.fn(),
  rejectOffer: vi.fn(),
}));

vi.mock("../api", () => ({
  api: {
    conversationDetail: mocks.conversationDetail,
    conversationSummary: mocks.conversationSummary,
    messages: mocks.messages,
    completeReservation: mocks.completeReservation,
    cancelReservation: mocks.cancelReservation,
    confirmReservation: mocks.confirmReservation,
    sendMessage: vi.fn(),
    sendOffer: vi.fn(),
    acceptOffer: vi.fn(),
    rejectOffer: mocks.rejectOffer,
    reserveForBuyer: vi.fn(),
    report: vi.fn(),
  },
  fmtPrice: (n: number) => `${n} Kč`,
}));

vi.mock("../auth", () => {
  const user = { id: 1 };
  return { useAuth: () => ({ user }) };
});
vi.mock("../alerts", () => {
  const markConversationSeen = vi.fn();
  const refresh = vi.fn(async () => undefined);
  return { useAlerts: () => ({ markConversationSeen, refresh }) };
});
vi.mock("../realtime", () => {
  const subscribe = () => () => undefined;
  return { useRealtime: () => ({ connected: true, subscribe }) };
});
vi.mock("../components/widgets", () => ({ UserRating: () => null }));

import Chat from "./Chat";

const reservation: ReservationSummary = {
  id: 55, listingId: 7, buyerId: 2, sellerId: 1, priceCzk: 100,
  status: "confirmed", confirmed: true, confirmedAt: "2026-12-01T00:00:00Z",
};

function detail(role: "buyer" | "seller", actions: ConversationDetail["reservationActions"]): ConversationDetail {
  return {
    id: 33, listingId: 7, buyerId: 2, sellerId: 1, createdAt: "2026-12-01T00:00:00Z", role,
    otherUser: { id: role === "seller" ? 2 : 1, displayName: "Protistrana", sellerType: "private" },
    listing: { id: 7, title: "Kolo", priceCzk: 100, status: "active", city: "Praha", sellerId: 1, sellerType: "private" },
    activeReservation: reservation,
    reservationActions: actions,
    transaction: null,
  };
}

function renderChat() {
  return render(
    <MemoryRouter initialEntries={["/chat/33"]}>
      <Routes><Route path="/chat/:id" element={<Chat />} /></Routes>
    </MemoryRouter>,
  );
}

beforeEach(() => {
  Object.values(mocks).forEach((m) => m.mockReset());
  mocks.conversationSummary.mockResolvedValue([]);
  mocks.messages.mockResolvedValue({ data: [], nextCursor: null });
  mocks.completeReservation.mockResolvedValue({ id: 55, status: "completed" });
  mocks.cancelReservation.mockResolvedValue({ ...reservation, status: "cancelled" });
  mocks.confirmReservation.mockResolvedValue({ ...reservation, status: "confirmed" });
  mocks.rejectOffer.mockResolvedValue({ id: 33 });
});

afterEach(() => cleanup());

describe("akce rezervace v chatu", () => {
  it("prodejce potvrdí prodej až po potvrzení v dialogu", async () => {
    mocks.conversationDetail.mockResolvedValue(detail("seller", {
      canConfirmReservation: false, canConfirmSale: true, canCancelReservation: true,
    }));
    renderChat();

    fireEvent.click(await screen.findByRole("button", { name: "Potvrdit prodej" }));
    expect(mocks.completeReservation).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Potvrdit prodej za 100 Kč" }));

    await waitFor(() => expect(mocks.completeReservation).toHaveBeenCalledWith(55));
  });

  it("prodejce potvrdí čekající rezervaci přes confirm endpoint", async () => {
    const pending: ReservationSummary = { ...reservation, status: "pending", confirmed: false, confirmedAt: null };
    mocks.conversationDetail.mockResolvedValue({
      ...detail("seller", {
        canConfirmReservation: true, canConfirmSale: false, canCancelReservation: true,
      }),
      activeReservation: pending,
    });
    renderChat();

    fireEvent.click(await screen.findByRole("button", { name: "Potvrdit rezervaci" }));
    fireEvent.click(screen.getAllByRole("button", { name: "Potvrdit rezervaci" }).at(-1)!);

    await waitFor(() => expect(mocks.confirmReservation).toHaveBeenCalledWith(55));
  });

  it("kupující může zrušit jen vlastní rezervaci a potvrzení prodeje nevidí", async () => {
    mocks.conversationDetail.mockResolvedValue(detail("buyer", {
      canConfirmReservation: false, canConfirmSale: false, canCancelReservation: true,
    }));
    renderChat();

    expect(await screen.findByRole("button", { name: "Zrušit rezervaci" })).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Potvrdit prodej" })).toBeNull();

    fireEvent.click(screen.getByRole("button", { name: "Zrušit rezervaci" }));
    fireEvent.click(screen.getAllByRole("button", { name: "Zrušit rezervaci" }).at(-1)!);

    await waitFor(() => expect(mocks.cancelReservation).toHaveBeenCalledWith(55));
  });

  it("prodejce zamítne cenovou nabídku až po potvrzení v dialogu", async () => {
    mocks.conversationDetail.mockResolvedValue(detail("seller", {
      canConfirmReservation: false, canConfirmSale: false, canCancelReservation: false,
    }));
    mocks.messages.mockResolvedValue({
      data: [{
        id: 77, conversationId: 33, senderId: 2, bodyText: "Nabízím 80 Kč",
        sentAt: "2026-12-01T00:00:00Z", kind: "offer", offerPriceCzk: 80, offerStatus: "pending",
      }],
      nextCursor: null,
    });
    renderChat();

    fireEvent.click(await screen.findByRole("button", { name: "Zamítnout" }));
    expect(mocks.rejectOffer).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Zamítnout nabídku" }));

    await waitFor(() => expect(mocks.rejectOffer).toHaveBeenCalledWith(33, 77));
  });

  it("kupující odmítnutí nabídky nevidí, jen stav zamítnuto", async () => {
    mocks.conversationDetail.mockResolvedValue(detail("buyer", {
      canConfirmReservation: false, canConfirmSale: false, canCancelReservation: false,
    }));
    mocks.messages.mockResolvedValue({
      data: [{
        id: 77, conversationId: 33, senderId: 1, bodyText: "Nabízím 80 Kč",
        sentAt: "2026-12-01T00:00:00Z", kind: "offer", offerPriceCzk: 80, offerStatus: "rejected",
      }],
      nextCursor: null,
    });
    renderChat();

    expect(await screen.findByText("Tato nabídka byla zamítnuta a cenu inzerátu nezměnila.")).toBeTruthy();
    expect(screen.queryByRole("button", { name: "Zamítnout" })).toBeNull();
  });
});
