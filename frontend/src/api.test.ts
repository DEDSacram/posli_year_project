// @vitest-environment jsdom
import { afterEach, beforeEach, describe, expect, it, vi } from "vitest";
import { api, downloadFile, revokeRefreshToken, saveTokens } from "./api";

function jsonResponse(body: unknown, status = 200): Response {
  return new Response(JSON.stringify(body), {
    status,
    headers: { "Content-Type": "application/json" },
  });
}

const OLD = { token: "old-access", refreshToken: "old-refresh" };
const NEW = { token: "new-access", refreshToken: "new-refresh" };

let fetchMock: ReturnType<typeof vi.fn>;

function routeFetch(handler: (url: string, init?: RequestInit) => Response | Promise<Response>) {
  fetchMock = vi.fn(async (input: RequestInfo | URL, init?: RequestInit) =>
    handler(String(input), init),
  );
  vi.stubGlobal("fetch", fetchMock);
}

function refreshCalls(): number {
  return fetchMock.mock.calls.filter(([u]) => String(u).includes("/auth/refresh")).length;
}

beforeEach(() => {
  localStorage.clear();
  saveTokens(OLD);
  vi.restoreAllMocks();
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe("obnova tokenu", () => {
  it("paralelní 401 obnoví token jen jednou a oba požadavky zopakuje", async () => {
    const seen = new Set<string>();
    routeFetch((url) => {
      if (url.includes("/auth/refresh")) return jsonResponse(NEW);
      if (!seen.has(url)) {
        seen.add(url);
        return jsonResponse({ code: "UNAUTHORIZED", messageCs: "Neplatny token" }, 401);
      }
      return jsonResponse({ data: [], nextCursor: null });
    });

    const [a, b] = await Promise.all([api.notifications(), api.conversations()]);

    expect(a.data).toEqual([]);
    expect(b.data).toEqual([]);
    expect(refreshCalls()).toBe(1);
    expect(JSON.parse(localStorage.getItem("bazar-tokens") ?? "null")).toEqual(NEW);
  });

  it("selhaná obnova vymaže tokeny i relaci a oznámí změnu", async () => {
    localStorage.setItem("bazar-user", JSON.stringify({ id: 7 }));
    const onAuth = vi.fn();
    window.addEventListener("bazar-auth-changed", onAuth);
    routeFetch((url) => {
      if (url.includes("/auth/refresh")) {
        return jsonResponse({ code: "INVALID_TOKEN", messageCs: "Neplatny refresh" }, 401);
      }
      return jsonResponse({ code: "UNAUTHORIZED", messageCs: "Neplatny token" }, 401);
    });

    await expect(api.notifications()).rejects.toThrow("Neplatny token");
    expect(localStorage.getItem("bazar-tokens")).toBeNull();
    expect(localStorage.getItem("bazar-user")).toBeNull();
    expect(onAuth).toHaveBeenCalled();
    window.removeEventListener("bazar-auth-changed", onAuth);
  });

  it("downloadFile po 401 obnoví token a pokus zopakuje", async () => {
    let downloads = 0;
    routeFetch((url) => {
      if (url.includes("/auth/refresh")) return jsonResponse(NEW);
      downloads += 1;
      if (downloads === 1) return jsonResponse({ code: "UNAUTHORIZED", messageCs: "x" }, 401);
      return new Response(new Blob(["a;b\n"]), { status: 200 });
    });
    const createObjectURL = vi.fn(() => "blob:fake");
    const revokeObjectURL = vi.fn();
    vi.stubGlobal("URL", { ...URL, createObjectURL, revokeObjectURL });

    await downloadFile("/admin/dac7/export?year=2026", "dac7.csv");

    expect(refreshCalls()).toBe(1);
    expect(downloads).toBe(2);
    expect(createObjectURL).toHaveBeenCalled();
  });

  it("revokeRefreshToken pošle odhlášení s aktuálním refresh tokenem", async () => {
    routeFetch(() => new Response(null, { status: 204 }));

    await revokeRefreshToken();

    expect(fetchMock).toHaveBeenCalledTimes(1);
    const [url, init] = fetchMock.mock.calls[0] as [string, RequestInit];
    expect(url).toContain("/auth/logout");
    expect(init.method).toBe("POST");
    expect(JSON.parse(String(init.body))).toEqual({ refreshToken: OLD.refreshToken });
  });

  it("revokeRefreshToken bez tokenu nic neposílá a selhání sítě ignoruje", async () => {
    routeFetch(() => Promise.reject(new Error("offline")));
    await revokeRefreshToken();
    saveTokens(null);
    await revokeRefreshToken();
    expect(fetchMock).toHaveBeenCalledTimes(1);
  });
});
