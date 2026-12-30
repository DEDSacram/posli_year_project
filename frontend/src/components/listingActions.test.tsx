// @vitest-environment jsdom
import { act, renderHook } from "@testing-library/react";
import type { ReactNode } from "react";
import { MemoryRouter } from "react-router-dom";
import { beforeEach, describe, expect, it, vi } from "vitest";
import type { Listing } from "../types";

const mocks = vi.hoisted(() => ({
  reserve: vi.fn(),
  conversation: vi.fn(),
  sendMessage: vi.fn(),
  nav: vi.fn(),
}));

vi.mock("../api", () => ({
  api: {
    reserve: mocks.reserve,
    conversation: mocks.conversation,
    sendMessage: mocks.sendMessage,
  },
  fmtPrice: (n: number) => `${n} Kč`,
}));

vi.mock("../auth", () => ({
  useAuth: () => ({ user: { id: 1 } }),
}));

vi.mock("react-router-dom", async (importOriginal) => ({
  ...(await importOriginal<typeof import("react-router-dom")>()),
  useNavigate: () => mocks.nav,
}));

import { useBuy } from "./listingActions";

const item = {
  id: 7, sellerId: 2, title: "Kolo", description: "", priceCzk: 1500,
  category: "Jiné", condition: "dobrý", city: "Praha", status: "active",
} as Listing;

function wrapper({ children }: { children: ReactNode }) {
  return <MemoryRouter>{children}</MemoryRouter>;
}

beforeEach(() => {
  Object.values(mocks).forEach((m) => m.mockReset());
  mocks.conversation.mockResolvedValue({ id: 33 });
  mocks.sendMessage.mockResolvedValue({});
  mocks.nav.mockResolvedValue(undefined);
});

describe("Koupit nyní / Rezervováno pro vás", () => {
  it("u existující rezervace jen otevře chat a nepošle makro zprávu", async () => {
    const { result } = renderHook(() => useBuy(), { wrapper });

    await act(() => result.current({ ...item, reservedForMe: true }));

    expect(mocks.reserve).not.toHaveBeenCalled();
    expect(mocks.sendMessage).not.toHaveBeenCalled();
    expect(mocks.nav).toHaveBeenCalledWith("/chat/33");
  });

  it("při nové rezervaci pošle úvodní zprávu právě jednou", async () => {
    mocks.reserve.mockResolvedValue({ id: 55, created: true });
    const { result } = renderHook(() => useBuy(), { wrapper });

    await act(() => result.current(item));

    expect(mocks.reserve).toHaveBeenCalledWith(7);
    expect(mocks.sendMessage).toHaveBeenCalledTimes(1);
    expect(mocks.sendMessage.mock.calls[0][1]).toContain("Rezervuji");
    expect(mocks.sendMessage.mock.calls[0][1]).not.toContain("#");
    expect(mocks.sendMessage.mock.calls[0][1]).not.toContain("55");
    expect(mocks.nav).toHaveBeenCalledWith("/chat/33");
  });

  it("při idempotentním opakování (created=false) makro znovu nepošle", async () => {
    mocks.reserve.mockResolvedValue({ id: 55, created: false });
    const { result } = renderHook(() => useBuy(), { wrapper });

    await act(() => result.current(item));

    expect(mocks.sendMessage).not.toHaveBeenCalled();
    expect(mocks.nav).toHaveBeenCalledWith("/chat/33");
  });
});
