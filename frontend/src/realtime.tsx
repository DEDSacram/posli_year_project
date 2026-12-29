import {
  createContext, useCallback, useContext, useEffect, useMemo, useRef, useState,
  type ReactElement, type ReactNode,
} from "react";
import { API_URL, getAccessToken, refreshSession } from "./api";
import type { ChatMessage, Notification } from "./types";

export type RealtimeEvent =
  | { type: "ready"; userId: number }
  | { type: "auth_error" }
  | { type: "pong" }
  | { type: "chat_message"; message: ChatMessage }
  | { type: "conversation_changed"; conversationId: number }
  | { type: "notification"; notification: Notification };

interface RealtimeValue {
  connected: boolean;
  subscribe: (handler: (event: RealtimeEvent) => void) => () => void;
}

const RealtimeCtx = createContext<RealtimeValue | null>(null);

/** WebSocket URL odvozený z API_URL (relativní /api → ws(s)://host/api/ws). */
export function realtimeUrl(apiUrl: string = API_URL, location: Location = window.location): string {
  const base = new URL(apiUrl, location.href);
  base.protocol = base.protocol === "https:" ? "wss:" : "ws:";
  base.pathname = `${base.pathname.replace(/\/$/, "")}/ws`;
  base.search = "";
  base.hash = "";
  return base.toString();
}

/**
 * WebSocket spojení pro živé zprávy/upozornění. Připojí se po přihlášení,
 * ověří se první zprávou (access token neputuje v URL) a po výpadku se
 * automaticky znovu připojuje s rostoucím odstupem.
 */
export function RealtimeProvider({
  user,
  children,
}: {
  user: { id: number } | null;
  children: ReactNode;
}): ReactElement {
  const [connected, setConnected] = useState(false);
  const listeners = useRef<Set<(event: RealtimeEvent) => void>>(new Set());

  const subscribe = useCallback((handler: (event: RealtimeEvent) => void) => {
    listeners.current.add(handler);
    return () => {
      listeners.current.delete(handler);
    };
  }, []);

  const userId = user?.id ?? null;
  useEffect(() => {
    if (!userId) {
      setConnected(false);
      return;
    }
    let disposed = false;
    let attempt = 0;
    let socket: WebSocket | null = null;
    let retryTimer: number | undefined;
    let pingTimer: number | undefined;

    const stopPing = () => {
      if (pingTimer !== undefined) {
        window.clearInterval(pingTimer);
        pingTimer = undefined;
      }
    };

    const schedule = () => {
      if (disposed) return;
      const delay = Math.min(15000, 1200 * 2 ** Math.min(attempt++, 4));
      retryTimer = window.setTimeout(() => void connect(), delay);
    };

    const connect = async () => {
      if (disposed) return;
      let token = getAccessToken();
      if (!token) {
        try {
          token = (await refreshSession())?.token ?? null;
        } catch {
          token = null;
        }
      }
      if (!token || disposed) {
        schedule();
        return;
      }
      try {
        const ws = new WebSocket(realtimeUrl());
        socket = ws;
        ws.onopen = () => {
          if (disposed) {
            ws.close();
            return;
          }
          ws.send(JSON.stringify({ type: "auth", token }));
        };
        ws.onmessage = (ev) => {
          let data: unknown;
          try {
            data = JSON.parse(String(ev.data));
          } catch {
            return;
          }
          if (!data || typeof data !== "object") return;
          const event = data as RealtimeEvent;
          if (event.type === "ready") {
            attempt = 0;
            if (!disposed) setConnected(true);
            stopPing();
            pingTimer = window.setInterval(() => {
              if (ws.readyState === WebSocket.OPEN) ws.send(JSON.stringify({ type: "ping" }));
            }, 25_000);
            return;
          }
          if (event.type === "pong") return;
          if (event.type === "auth_error") {
            ws.close();
            return;
          }
          for (const handler of listeners.current) {
            try {
              handler(event);
            } catch {
              /* chyba jednoho odběratele nesmí shodit ostatní */
            }
          }
        };
        ws.onclose = () => {
          if (socket === ws) socket = null;
          stopPing();
          if (!disposed) {
            setConnected(false);
            schedule();
          }
        };
        ws.onerror = () => {
          try {
            ws.close();
          } catch {
            /* už zavřeno */
          }
        };
      } catch {
        schedule();
      }
    };

    void connect();
    return () => {
      disposed = true;
      if (retryTimer !== undefined) window.clearTimeout(retryTimer);
      stopPing();
      const ws = socket;
      socket = null;
      if (ws) {
        ws.onclose = null;
        ws.onopen = null;
        ws.onmessage = null;
        try {
          ws.close();
        } catch {
          /* už zavřeno */
        }
      }
      setConnected(false);
    };
  }, [userId]);

  const value = useMemo<RealtimeValue>(() => ({ connected, subscribe }), [connected, subscribe]);
  return <RealtimeCtx.Provider value={value}>{children}</RealtimeCtx.Provider>;
}

const NOOP_REALTIME: RealtimeValue = {
  connected: false,
  subscribe: () => () => undefined,
};

export function useRealtime(): RealtimeValue {
  return useContext(RealtimeCtx) ?? NOOP_REALTIME;
}
