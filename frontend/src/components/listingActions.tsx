import { useCallback } from "react";
import { useNavigate } from "react-router-dom";
import { api, fmtPrice } from "../api";
import { useAuth } from "../auth";
import type { Listing } from "../types";
import { bustInterest } from "./interest";
import { toastError } from "./toast";

export const reserveMessage = (item: Listing, txId: number): string =>
  `✅ Rezervuji „${item.title}“ za ${fmtPrice(item.priceCzk)} ` +
  `(rezervace #${txId}). Domluvme si předání.`;

export const offerMessage = (item: Listing, price: number): string =>
  `💰 Nabízím ${fmtPrice(price)} za „${item.title}“. Platí?`;

/**
 * „Koupit nyní“ — nově rezervuje inzerát a pošle úvodní zprávu. Když už
 * rezervace pro přihlášeného existuje, jen otevře chat bez další zprávy.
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
        // Existující rezervace (např. tlačítko „Rezervováno pro vás“) jen otevře chat.
        const reservation = item.reservedForMe ? null : await api.reserve(item.id);
        const conv = await api.conversation(item.id);
        bustInterest(item.id);
        // Zprávu posíláme jen při skutečném vzniku rezervace, ne při idempotentním opakování.
        if (reservation?.created) {
          try {
            await api.sendMessage(conv.id, reserveMessage(item, reservation.id));
          } catch {
            /* rezervace platí i bez zprávy */
          }
        }
        nav(`/chat/${conv.id}`);
      } catch (e) {
        toastError(e);
      }
    },
    [user, nav],
  );
}

/** „Napsat prodejci“ — otevře konverzaci k inzerátu (i když je rezervovaný). */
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
        nav(`/chat/${conv.id}`);
      } catch (e) {
        toastError(e);
      }
    },
    [user, nav],
  );
}
