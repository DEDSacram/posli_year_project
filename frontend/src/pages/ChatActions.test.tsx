// @vitest-environment jsdom
import { cleanup, fireEvent, render, screen, waitFor } from "@testing-library/react";
import { MemoryRouter, Route, Routes } from "react-router-dom";
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import type { ConversationDetail, TransactionSummary } from "../types";

const mocks = vi.hoisted(() => ({
  conversationDetail: vi.fn(),
  conversationSummary: vi.fn(),
  messages: vi.fn(),
  completeTransaction: vi.fn(),
  cancelTransaction: vi.fn(),
}));

vi.mock("../api", () => ({
  api: {
    conversationDetail: mocks.conversationDetail,
    conversationSummary: mocks.conversationSummary,
    messages: mocks.messages,
    completeTransaction: mocks.completeTransaction,
    cancelTransaction: mocks.cancelTransaction,
    sendMessage: vi.fn(),
    sendOffer: vi.fn(),
    acceptOffer: vi.fn(),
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

const reservation: TransactionSummary = {
  id: 55, listingId: 7, buyerId: 2, sellerId: 1, priceCzk: 100,
  status: "reserved", completedAt: null, withdrawnAt: null,
  confirmed: true, confirmedAt: "2026-12-01T00:00:00Z",
};

function detail(role: "buyer" | "seller", actions: ConversationDetail["reservationActions"]): ConversationDetail {
  return {
    id: 33, listingId: 7, buyerId: 2, sellerId: 1, createdAt: "2026-12-01T00:00:00Z", role,
    otherUser: { id: role === "seller" ? 2 : 1, displayName: "Protistrana", sellerType: "private" },
    listing: { id: 7, title: "Kolo", priceCzk: 100, status: "active", city: "Praha", sellerId: 1, sellerType: "private" },
    activeReservation: reservation,
    reservationActions: actions,
    transaction: reservation,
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
  mocks.completeTransaction.mockResolvedValue({ ...reservation, status: "completed" });
  mocks.cancelTransaction.mockResolvedValue({ ...reservation, status: "cancelled" });
});

afterEach(() => cleanup());

describe("akce rezervace v chatu", () => {
  it("prodejce potvrdí prodej až po potvrzení v dialogu", async () => {
    mocks.conversationDetail.mockResolvedValue(detail("seller", {
      canConfirmReservation: false, canConfirmSale: true, canCancelReservation: true,
    }));
    renderChat();

    fireEvent.click(await screen.findByRole("button", { name: "Potvrdit prodej" }));
    expect(mocks.completeTransaction).not.toHaveBeenCalled();
    fireEvent.click(screen.getByRole("button", { name: "Potvrdit prodej za 100 Kč" }));

    await waitFor(() => expect(mocks.completeTransaction).toHaveBeenCalledWith(55));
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

    await waitFor(() => expect(mocks.cancelTransaction).toHaveBeenCalledWith(55));
  });
});
