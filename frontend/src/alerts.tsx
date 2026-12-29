import {
  createContext, useCallback, useContext, useEffect, useRef, useState,
  type ReactNode,
} from "react";
import { api, fmtPrice } from "./api";
import { useRealtime } from "./realtime";
import type { ConversationSummary, Notification } from "./types";

/** Nepřečtená upozornění (zlevnění uložených inzerátů) a nepřečtené chaty. */
export interface Alert {
  kind: "notification" | "chat";
  id: number | string;
  title: string;
  subtitle?: string;
  href: string;
}

interface AlertsValue {
  notifications: Notification[];
  unread: number;
  chatCount: number;
  alerts: Alert[];
  markNotificationRead: (id: number) => Promise<void>;
  markAllNotificationsRead: () => Promise<void>;
  markConversationSeen: (conversationId: number, latestId: number) => void;
  refresh: () => Promise<void>;
}

const AlertsCtx = createContext<AlertsValue | null>(null);

/**
 * Backend nemá doručenky zpráv, proto si držíme ID naposledy přečtené zprávy
 * v localStorage. Nepřečtená upozornění na zlevnění už backend vrací sám.
 */
const SEEN_KEY = "bazar-seen";

function loadSeen(): Record<string, number> {
  try {
    const parsed: unknown = JSON.parse(localStorage.getItem(SEEN_KEY) ?? "{}");
    return parsed && typeof parsed === "object" ? (parsed as Record<string, number>) : {};
  } catch {
    return {};
  }
}

function storeSeen(map: Record<string, number>): void {
  localStorage.setItem(SEEN_KEY, JSON.stringify(map));
}

/**
 * Nepřečtené chaty ze souhrnu konverzací: poslední zpráva není vlastní
 * a její id je větší než naposledy viděné.
 */
export function summaryToAlerts(
  summaries: ConversationSummary[],
  seen: Record<string, number>,
  myId: number,
): Alert[] {
  const out: Alert[] = [];
  for (const s of summaries) {
    const last = s.lastMessage;
    if (!last || last.senderId === myId) continue;
    if (last.id <= (seen[s.conversationId] ?? 0)) continue;
    out.push({
      kind: "chat",
      id: s.conversationId,
      title: s.otherDisplayName || `#${s.otherUserId}`,
      subtitle: `${s.listingTitle || `inzerát #${s.listingId}`} — ${(last.bodyText ?? "").slice(0, 60)}`,
      href: `/chat/${s.conversationId}`,
    });
  }
  return out;
}

export function AlertsProvider({
  user,
  children,
}: {
  user: { id: number } | null;
  children: ReactNode;
}): React.ReactElement {
  const [notifications, setNotifications] = useState<Notification[]>([]);
  const [chatAlerts, setChatAlerts] = useState<Alert[]>([]);
  const timer = useRef<ReturnType<typeof setInterval> | null>(null);
  const { connected: realtimeConnected, subscribe } = useRealtime();

  const loadNotifications = useCallback(async () => {
    const page = await api.notifications();
    setNotifications(page.data ?? []);
  }, []);

  /** Zjistí nepřečtené zprávy jedním souhrnným voláním (žádné N+1 per konverzace). */
  const loadChat = useCallback(async () => {
    const summaries = await api.conversationSummary();
    setChatAlerts(summaryToAlerts(summaries, loadSeen(), user?.id ?? -1));
  }, [user?.id]);

  const refreshInFlight = useRef(false);
  const refresh = useCallback(async () => {
    if (!user) {
      setNotifications([]);
      setChatAlerts([]);
      return;
    }
    if (refreshInFlight.current) return; // další tik pollingu počká na předchozí doběhnutí
    refreshInFlight.current = true;
    try {
      await Promise.all([loadNotifications(), loadChat()]);
    } catch {
      /* offline nebo odhlášený — necháme poslední stav */
    } finally {
      refreshInFlight.current = false;
    }
  }, [user, loadNotifications, loadChat]);

  useEffect(() => {
    void refresh();
    if (timer.current) clearInterval(timer.current);
    // Když je WebSocket připojený, události chodí živě; polling je jen záložní.
    if (user && !realtimeConnected) {
      timer.current = setInterval(() => void refresh(), 20_000);
    }
    return () => {
      if (timer.current) clearInterval(timer.current);
    };
  }, [user, refresh, realtimeConnected]);

  // Živé události ze serveru: nové upozornění / zpráva v chatu.
  useEffect(() => {
    return subscribe((event) => {
      if (event.type === "notification") {
        const incoming = event.notification;
        setNotifications((prev) => {
          if (prev.some((n) => n.id === incoming.id)) return prev;
          return [incoming, ...prev];
        });
      } else if (event.type === "chat_message" || event.type === "conversation_changed") {
        void loadChat().catch(() => undefined);
      }
    });
  }, [subscribe, loadChat]);

  const markNotificationRead = useCallback(
    async (id: number) => {
      setNotifications((prev) =>
        prev.map((n) => (n.id === id ? { ...n, read: true } : n)),
      );
      try {
        await api.markRead(id);
      } catch {
        void loadNotifications(); // nechápeme stav serveru, načteme znovu
      }
    },
    [loadNotifications],
  );

  const markAllNotificationsRead = useCallback(async () => {
    setNotifications((prev) => prev.map((n) => ({ ...n, read: true })));
    try {
      await api.markAllRead();
    } catch {
      void loadNotifications();
    }
  }, [loadNotifications]);

  const markConversationSeen = useCallback((conversationId: number, latestId: number) => {
    const seen = loadSeen();
    seen[conversationId] = Math.max(seen[conversationId] ?? 0, latestId);
    storeSeen(seen);
    setChatAlerts((prev) => prev.filter((a) => a.id !== conversationId));
  }, []);

  const unreadNotifications = notifications.filter((n) => !n.read);

  const alerts: Alert[] = [
    ...unreadNotifications.map((n) => ({
      kind: "notification" as const,
      id: n.id,
      title: n.title,
      subtitle:
        n.oldPriceCzk != null && n.newPriceCzk != null
          ? `Cena klesla z ${fmtPrice(n.oldPriceCzk)} na ${fmtPrice(n.newPriceCzk)}`
          : undefined,
      href: `/inzerat/${n.listingId}`,
    })),
    ...chatAlerts,
  ];

  return (
    <AlertsCtx.Provider
      value={{
        notifications,
        unread: unreadNotifications.length,
        chatCount: chatAlerts.length,
        alerts,
        markNotificationRead,
        markAllNotificationsRead,
        markConversationSeen,
        refresh,
      }}
    >
      {children}
    </AlertsCtx.Provider>
  );
}

export function useAlerts(): AlertsValue {
  const ctx = useContext(AlertsCtx);
  if (!ctx) throw new Error("useAlerts musí být použito uvnitř <AlertsProvider>.");
  return ctx;
}