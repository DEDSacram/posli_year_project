import { useCallback, useState, type ReactElement } from "react";
import { useNavigate } from "react-router-dom";
import { api } from "../api";
import { useAuth } from "../auth";
import type { Listing } from "../types";
import QuickView from "./QuickView";
import { bustInterest } from "./interest";
import { toastError } from "./toast";

export const INTEREST_TEMPLATE =
  "Dobrý den, mám o vaši nabídku zájem. Je ještě dostupná?";

export const reserveMessage = (item: Listing, txId: number): string =>
  `✅ Rezervuji „${item.title}“ za ${Number(item.priceCzk).toLocaleString("cs-CZ")} Kč ` +
  `(rezervace #${txId}). Domluvme si předání.`;

export const offerMessage = (item: Listing, price: number): string =>
  `💰 Nabízím ${Number(price).toLocaleString("cs-CZ")} Kč za „${item.title}“. Platí?`;

/**
 * „Koupit nyní“ — rezervuje inzerát a otevře chat s předvyplněnou zprávou,
 * aby prodejce hned věděl, o co jde.
 */
export function useBuy(): (item: Listing) => Promise<void> {
  const { user } = useAuth();
  const nav = useNavigate();

  return useCallback(
    async (item: Listing) => {
      if (!user) {
        nav("/prihlaseni");
        return;
      }
      try {
        const tx = await api.reserve(item.id);
        const conv = await api.conversation(item.id);
        bustInterest(item.id);
        try {
          await api.sendMessage(conv.id, reserveMessage(item, tx.id));
        } catch {
          /* rezervace platí i bez zprávy */
        }
        nav(`/chat/${conv.id}`);
      } catch (e) {
        toastError(e);
      }
    },
    [user, nav],
  );
}

/** Rychlá reakce — jedním klikem otevře konverzaci s předvyplněnou zprávou zájmu. */
export function useContact(): (item: Listing) => Promise<void> {
  const { user } = useAuth();
  const nav = useNavigate();

  return useCallback(
    async (item: Listing) => {
      if (!user) {
        nav("/prihlaseni");
        return;
      }
      try {
        const conv = await api.conversation(item.id);
        bustInterest(item.id);
        try {
          await api.sendMessage(conv.id, INTEREST_TEMPLATE);
        } catch {
          /* konverzace existuje — stačí ji otevřít */
        }
        nav(`/chat/${conv.id}`);
      } catch (e) {
        toastError(e);
      }
    },
    [user, nav],
  );
}

export type QuickViewHandle = [(item: Listing) => void, ReactElement | null];

/** Rychlý náhled bez odchodu z feedu (sdílený stav pro Home + Hledat + Oblíbené). */
export function useQuickView(contact?: (item: Listing) => Promise<void>): QuickViewHandle {
  const [quick, setQuick] = useState<Listing | null>(null);
  const buy = useBuy();
  const fallbackContact = useContact();
  const contactFn = contact ?? fallbackContact;

  const view = quick ? (
    <QuickView
      item={quick}
      onClose={() => setQuick(null)}
      onBuy={(it) => {
        setQuick(null);
        void buy(it);
      }}
      onContact={(it) => {
        setQuick(null);
        void contactFn(it);
      }}
    />
  ) : null;

  return [setQuick, view];
}
