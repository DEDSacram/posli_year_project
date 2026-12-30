import {
  createContext, useCallback, useContext, useEffect, useState,
  type ReactNode,
} from "react";
import { api, hasAccessToken, refreshSession, revokeRefreshToken, saveTokens } from "./api";
import type { Session } from "./types";
import { AUTH_EVT } from "./components/favs";

const USER_KEY = "bazar-user";

interface AuthValue {
  user: Session | null;
  loggedIn: boolean;
  /** Nějaká administrační role z podepsaného access tokenu (řídí viditelnost administrace). */
  isAdmin: boolean;
  /** Konkrétní role (SUPPORT, COMPLIANCE, FINANCE, ADMIN) pro řízení sekcí. */
  roles: string[];
  login: (email: string, password: string) => Promise<void>;
  register: (email: string, password: string, displayName: string, sellerType: string) => Promise<void>;
  logout: () => void;
  /** Načte veřejné profilové údaje (zobrazované jméno) do relace. */
  refreshUser: () => Promise<void>;
}

const AuthCtx = createContext<AuthValue | null>(null);

function readSession(): Session | null {
  try {
    return JSON.parse(localStorage.getItem(USER_KEY) ?? "null") as Session | null;
  } catch {
    return null;
  }
}

/** Přečte role z access JWT (bez ověřování podpisu — jen pro zobrazení UI; API si role hlídá samo). */
export function rolesFromToken(token: string | null | undefined): string[] {
  if (!token) return [];
  try {
    const part = token.split(".")[1];
    if (!part) return [];
    const b64 = part.replace(/-/g, "+").replace(/_/g, "/");
    const padded = b64 + "=".repeat((4 - (b64.length % 4)) % 4);
    const payload = JSON.parse(atob(padded)) as { roles?: unknown };
    return Array.isArray(payload.roles) ? payload.roles.filter((r): r is string => typeof r === "string") : [];
  } catch {
    return [];
  }
}

export function isAdminToken(token: string | null | undefined): boolean {
  return rolesFromToken(token).length > 0;
}

/** Doplní do relace veřejné zobrazované jméno (avatar, jméno prodejce). */
async function loadDisplayName(id: number): Promise<string | undefined> {
  try {
    const p = await api.profile(id);
    return p.displayName;
  } catch {
    return undefined;
  }
}

export function AuthProvider({ children }: { children: ReactNode }): React.ReactElement {
  const [user, setUser] = useState<Session | null>(readSession);
  // Po reloadu je access token jen v paměti — než proběhne bootstrap přes httpOnly
  // refresh cookie, nemontujeme strom stránek (jinak jeho efekty pálí požadavky bez tokenu).
  const [booting, setBooting] = useState<boolean>(() => {
    const saved = readSession();
    return !!saved && !hasAccessToken();
  });

  // Relace se zrcadlí v localStorage, aby přežila reload stránky.
  useEffect(() => {
    if (user) localStorage.setItem(USER_KEY, JSON.stringify(user));
    else localStorage.removeItem(USER_KEY);
  }, [user]);

  const refreshUser = useCallback(async () => {
    const current = readSession();
    if (!current || current.displayName) return;
    const displayName = await loadDisplayName(current.id);
    if (displayName) setUser((u) => (u ? { ...u, displayName } : u));
  }, []);

  useEffect(() => {
    void refreshUser();
  }, [refreshUser]);

  // Bootstrap relace po reloadu: obnov access token z httpOnly cookie a teprve pak pustíme aplikaci.
  useEffect(() => {
    if (!booting) return;
    let live = true;
    void refreshSession()
      .then(async (t) => {
        if (!live) return;
        if (t) {
          const displayName = await loadDisplayName(t.id);
          if (!live) return;
          setUser({ id: t.id, displayName, isAdmin: isAdminToken(t.token), roles: rolesFromToken(t.token) });
        } else {
          setUser(null);
        }
        setBooting(false);
      })
      .catch(() => {
        if (!live) return;
        setUser(null);
        setBooting(false);
      });
    return () => {
      live = false;
    };
  }, [booting]);

  // Když api.ts ukončí relaci (neplatný refresh), synchronizuj i kontext —
  // jinak by UI dál tvrdilo, že je uživatel přihlášený.
  useEffect(() => {
    const onAuthChanged = (): void => {
      if (!readSession()) setUser(null);
    };
    window.addEventListener(AUTH_EVT, onAuthChanged);
    return () => window.removeEventListener(AUTH_EVT, onAuthChanged);
  }, []);

  /** Uloží tokeny, načte profil a upozorní ostatní hooky (oblíbené, chat). */
  const establishSession = useCallback(async (id: number, token: string, refreshToken: string) => {
    saveTokens({ token, refreshToken });
    window.dispatchEvent(new Event(AUTH_EVT));
    setUser({ id, displayName: await loadDisplayName(id), isAdmin: isAdminToken(token), roles: rolesFromToken(token) });
  }, []);

  const login = useCallback(
    async (email: string, password: string) => {
      const data = await api.login(email, password);
      await establishSession(data.id, data.token, data.refreshToken);
    },
    [establishSession],
  );

  const register = useCallback(
    async (email: string, password: string, displayName: string, sellerType: string) => {
      const data = await api.register(email, password, displayName, sellerType);
      await establishSession(data.id, data.token, data.refreshToken);
    },
    [establishSession],
  );

  const logout = useCallback(() => {
    void revokeRefreshToken();
    saveTokens(null);
    setUser(null);
    window.dispatchEvent(new Event(AUTH_EVT));
  }, []);

  const roleList = user?.roles ?? [];
  const value: AuthValue = {
    user,
    loggedIn: !!user,
    isAdmin: !!user?.isAdmin || roleList.length > 0,
    roles: roleList,
    login,
    register,
    logout,
    refreshUser,
  };

  return (
    <AuthCtx.Provider value={value}>
      {booting ? (
        <div className="min-h-screen flex items-center justify-center text-gray-500">Načítám…</div>
      ) : (
        children
      )}
    </AuthCtx.Provider>
  );
}

export function useAuth(): AuthValue {
  const ctx = useContext(AuthCtx);
  if (!ctx) throw new Error("useAuth musí být použito uvnitř <AuthProvider>.");
  return ctx;
}

/** Volitelný přístup k přihlášení pro komponenty, které mohou běžet i bez AuthProvideru (např. testy). */
export function useOptionalAuth(): Pick<AuthValue, "user"> | null {
  return useContext(AuthCtx);
}