import { formatCzk } from "./money";
import type {
  AdminUser, ApiErrorBody, AuditEntry, AuthResponse, Badges, ChatMessage, ConsentState, Conversation,
  ConversationDetail, ConversationSummary,
  Dac7Status, Dac7Summary, DealOverview, Dispute, GeoPlace, Listing, ListingPayload,
  ModerationReport, ModerationReportDetail, Notification, Page, PendingVerification, Rating, Report,
  Reservation, Review, RightsInfo, SaleTransaction, SellerInfo, Tokens, UserProfile, VerificationState,
  WithdrawalRights,
} from "./types";

/**
 * Adresa REST API. Výchozí "/api" = stejný origin (produkční nginx i Vite dev
 * server proxy na backend) — veřejná nasazení pak nemusí přepisovat build.
 * Přepis přes VITE_API_URL má smysl jen pro přímé volání backendu mimo proxy.
 */
export const API_URL: string = import.meta.env.VITE_API_URL ?? "/api";

/** Chyba volání API — nese HTTP stav, kód a českou hlášku. */
export class ApiError extends Error {
  readonly status: number;
  readonly code?: string;

  constructor(status: number, message: string, code?: string) {
    super(message);
    this.name = "ApiError";
    this.status = status;
    if (code !== undefined) this.code = code;
  }
}

const SESSION_MARKER_KEY = "bazar-session";

/**
 * Přístupový token žije jen v paměti JS — refresh token má httpOnly cookie
 * a do úložiště se nikdy nedostane. Marker v localStorage je jen necitlivý
 * příznak „relace existuje" (pro rozlišení host/přihlášený před bootstrap refreshem).
 */
let memoryAccessToken: string | null = null;

export function hasAccessToken(): boolean {
  return memoryAccessToken !== null;
}

/** Aktuální access token v paměti (pro WebSocket autentizaci). */
export function getAccessToken(): string | null {
  return memoryAccessToken;
}

export function hasSessionHint(): boolean {
  if (memoryAccessToken !== null) return true;
  try {
    return localStorage.getItem(SESSION_MARKER_KEY) === "1";
  } catch {
    return false;
  }
}

function loadTokens(): Tokens | null {
  return memoryAccessToken ? { token: memoryAccessToken, refreshToken: "" } : null;
}

export function saveTokens(t: Tokens | null): void {
  memoryAccessToken = t?.token ?? null;
  try {
    if (t) localStorage.setItem(SESSION_MARKER_KEY, "1");
    else localStorage.removeItem(SESSION_MARKER_KEY);
    localStorage.removeItem("bazar-tokens"); // starší úložiště s refresh tokenem — nikdy už se nepoužívá
  } catch {
    /* úložiště nedostupné — token zůstává jen v paměti */
  }
}

/** Jedna obnova tokenu najednou — paralelní 401 nesmí refresh volat vícekrát. */
let refreshInFlight: Promise<AuthResponse | null> | null = null;

/** Ukončí relaci i v úložišti uživatele a oznámí to zbytku aplikace. */
function expireSession(): void {
  saveTokens(null);
  try {
    localStorage.removeItem("bazar-user");
  } catch {
    /* úložiště nedostupné — stejně jen tokeny */
  }
  if (typeof window !== "undefined") {
    window.dispatchEvent(new Event("bazar-auth-changed"));
  }
}

async function refreshTokens(): Promise<AuthResponse | null> {
  if (refreshInFlight) return refreshInFlight;
  refreshInFlight = (async (): Promise<AuthResponse | null> => {
    try {
      // Jednorázová migrace: starší buildy měly refresh token v localStorage.
      let legacyRefresh: string | undefined;
      try {
        const legacy: unknown = JSON.parse(localStorage.getItem("bazar-tokens") ?? "null");
        legacyRefresh = (legacy as { refreshToken?: string } | null)?.refreshToken;
      } catch {
        /* žádný starý token */
      }
      const res = await fetch(`${API_URL}/auth/refresh`, {
        method: "POST",
        credentials: "include",
        headers: { "Content-Type": "application/json" },
        body: JSON.stringify(legacyRefresh ? { refreshToken: legacyRefresh } : {}),
      });
      if (!res.ok) {
        expireSession();
        return null;
      }
      const data = (await res.json()) as AuthResponse;
      saveTokens(data);
      return data;
    } catch {
      return null;
    } finally {
      refreshInFlight = null;
    }
  })();
  return refreshInFlight;
}

/** Bootstrap relace po reloadu stránky (access token je jen v paměti, refresh drží cookie). */
export async function refreshSession(): Promise<AuthResponse | null> {
  return refreshTokens();
}

/** Odhlášení na serveru — zneplatní refresh token (cookie). Best-effort, chyby ignoruje. */
export async function revokeRefreshToken(): Promise<void> {
  try {
    await fetch(`${API_URL}/auth/logout`, {
      method: "POST",
      credentials: "include",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify({}),
    });
  } catch {
    /* offline — lokální odhlášení proběhne stejně */
  }
}

interface RequestOptions {
  method?: string;
  body?: unknown;
  form?: FormData;
  auth?: boolean;
  /** Vnitřní příznak — zabraňuje nekonečné smyčce při obnově tokenu. */
  retried?: boolean;
}

async function request<T>(path: string, options: RequestOptions = {}): Promise<T> {
  const { method = "GET", body, form, auth = false, retried = false } = options;
  const headers: Record<string, string> = {};
  let payload: BodyInit | undefined;
  if (form) {
    payload = form;
  } else if (body !== undefined) {
    headers["Content-Type"] = "application/json";
    payload = JSON.stringify(body);
  }
  if (auth) {
    const t = loadTokens();
    if (t?.token) headers.Authorization = `Bearer ${t.token}`;
  }

  const res = await fetch(`${API_URL}${path}`, { method, headers, body: payload, credentials: "include" });

  // Vypršel přístupový token — zkusíme ho jednou vyměnit a požadavek zopakovat.
  if (res.status === 401 && auth && !retried) {
    const next = await refreshTokens();
    if (next?.token) return request<T>(path, { method, body, form, auth, retried: true });
  }

  if (res.status === 204) return undefined as T;

  const contentType = res.headers.get("content-type") ?? "";
  const isJson = contentType.includes("application/json");
  const data: unknown = isJson ? await res.json().catch(() => null) : await res.text();

  if (!res.ok) {
    if (isJson && data && typeof data === "object") {
      const e = data as Partial<ApiErrorBody>;
      throw new ApiError(res.status, e.messageCs ?? `Chyba ${res.status}`, e.code);
    }
    const text = typeof data === "string" ? data.trim() : "";
    throw new ApiError(res.status, text || `Chyba ${res.status}`);
  }
  return data as T;
}

/** Stažení souboru z chráněného endpointu (admin exporty) — vč. obnovy tokenu při 401. */
export async function downloadFile(path: string, fallbackName: string): Promise<void> {
  const doFetch = async (): Promise<Response> => {
    const t = loadTokens();
    if (!t?.token) throw new ApiError(401, "Nejste přihlášeni.");
    return fetch(`${API_URL}${path}`, { headers: { Authorization: `Bearer ${t.token}` }, credentials: "include" });
  };
  let res = await doFetch();
  if (res.status === 401) {
    const next = await refreshTokens();
    if (next?.token) res = await doFetch();
  }
  if (!res.ok) throw new ApiError(res.status, "Export selhal.");
  const blob = await res.blob();
  const url = URL.createObjectURL(blob);
  const a = document.createElement("a");
  a.href = url;
  a.download = fallbackName;
  a.click();
  setTimeout(() => URL.revokeObjectURL(url), 5000);
}

type Id = number | string;

/** Tenká vrstva nad REST API — jedna metoda na endpoint, bez logiky UI. */
export const api = {
  // ---------- auth ----------
  register: (email: string, password: string, displayName: string, sellerType: string) =>
    request<AuthResponse>("/auth/register", { method: "POST", body: { email, password, displayName, sellerType } }),
  login: (email: string, password: string) =>
    request<AuthResponse>("/auth/login", { method: "POST", body: { email, password } }),

  // ---------- uživatelé ----------
  profile: (id: Id) => request<UserProfile>(`/users/${id}`),
  badges: (id: Id) => request<Badges>(`/users/${id}/badges`),
  rating: (id: Id) => request<Rating>(`/users/${id}/rating`),
  reviewsOfUser: (id: Id, role: "seller" | "buyer" = "seller", cursor?: number | null) =>
    request<Page<Review>>(
      `/users/${id}/reviews?role=${role}${cursor ? `&cursor=${cursor}` : ""}`),
  mySellerInfo: () => request<SellerInfo>("/users/me/seller-info", { auth: true }),
  saveSellerInfo: (payload: Record<string, unknown>) =>
    request<{ status: string }>("/users/me/seller-info", { method: "PATCH", body: payload, auth: true }),
  dac7Status: () => request<Dac7Status>("/seller/me/dac7-status", { auth: true }),
  myVerification: () => request<VerificationState>("/seller/me/verification", { auth: true }),
  /** Nahrání dokladu totožnosti obchodníka (musí před dokončením profilu). Backend vrací jen {status:"ok"}. */
  uploadIdDocument: (file: File) => upload<{ status: string }>("/users/me/id-document", file),
  myLocation: () => request<{ hasProfile: boolean; city: string | null; postalCode: string | null; country: string | null }>(
    "/seller/me/location", { auth: true }),
  saveLocation: (city: string, postalCode: string) =>
    request<unknown>("/seller/me/location", { method: "PATCH", body: { city, postalCode }, auth: true }),
  exportMe: () => request<Record<string, unknown>>("/users/me/export", { auth: true }),
  deleteMe: () => request<{ status: string }>("/users/me", { method: "DELETE", auth: true }),
  consents: () => request<ConsentState>("/consents", { auth: true }),
  consent: (purpose: string, granted: boolean) =>
    request<{ id: number; purpose: string; granted: boolean }>("/consents", { method: "POST", body: { purpose, granted }, auth: true }),

  // ---------- inzeráty ----------
  feed: (cursor?: number | null, limit = 12) =>
    request<Page<Listing>>(`/listings/feed?limit=${limit}${cursor ? `&cursor=${cursor}` : ""}`),
  myListings: (cursor?: number | string | null, limit = 50) =>
    request<Page<Listing>>(`/listings/mine?limit=${limit}${cursor ? `&cursor=${cursor}` : ""}`, { auth: true }),
  searchListings: (params: URLSearchParams) =>
    request<Page<Listing>>(`/listings/search?${params.toString()}`),
  listing: (id: Id) => request<Listing>(`/listings/${id}`, { auth: true }),
  createListing: (payload: ListingPayload) =>
    request<Listing>("/listings", { method: "POST", body: payload, auth: true }),
  updateListing: (id: Id, payload: Partial<ListingPayload>) =>
    request<Listing>(`/listings/${id}`, { method: "PUT", body: payload, auth: true }),
  deleteListing: (id: Id) => request<unknown>(`/listings/${id}`, { method: "DELETE", auth: true }),
  uploadListingImage: (id: Id, file: File) => upload(`/listings/${id}/images`, file),
  deleteListingImage: (id: Id, imgId: Id) =>
    request<unknown>(`/listings/${id}/images/${imgId}`, { method: "DELETE", auth: true }),
  rightsInfo: (id: Id) => request<RightsInfo>(`/listings/${id}/rights-info`, { auth: true }),

  // ---------- oblíbené ----------
  favoriteIds: () => request<{ ids: number[] }>("/favorites/ids", { auth: true }),
  myFavorites: () => request<Page<Listing>>("/favorites/mine", { auth: true }),
  addFavorite: (listingId: Id) =>
    request<{ favorited: boolean }>(`/favorites/${listingId}`, { method: "POST", auth: true }),
  removeFavorite: (listingId: Id) =>
    request<{ favorited: boolean }>(`/favorites/${listingId}`, { method: "DELETE", auth: true }),

  // ---------- upozornění ----------
  notifications: (cursor?: number | null) =>
    request<Page<Notification>>(`/notifications${cursor ? `?cursor=${cursor}` : ""}`, { auth: true }),
  markRead: (id: Id) => request<{ id: number; read: boolean }>(`/notifications/${id}/read`, { method: "POST", auth: true }),
  markAllRead: () => request<{ marked: number }>("/notifications/read-all", { method: "POST", auth: true }),

  // ---------- rezervace a transakce ----------
  myReservations: (role: "all" | "buyer" | "seller" = "all") =>
    request<Page<Reservation>>(`/reservations/mine?role=${role}`, { auth: true }),
  reserve: (listingId: number) =>
    request<Reservation & { created: boolean }>("/reservations", {
      method: "POST",
      body: { listingId },
      auth: true,
    }),
  confirmReservation: (id: Id) =>
    request<Reservation>(`/reservations/${id}/confirm`, { method: "POST", auth: true }),
  cancelReservation: (id: Id) =>
    request<Reservation>(`/reservations/${id}/cancel`, { method: "POST", auth: true }),
  completeReservation: (id: Id) =>
    request<SaleTransaction>(`/reservations/${id}/complete`, { method: "POST", auth: true }),
  myTransactions: (role: "all" | "buyer" | "seller" = "all") =>
    request<Page<SaleTransaction>>(`/transactions/mine?role=${role}`, { auth: true }),
  dealOverview: () => request<DealOverview>("/transactions/overview", { auth: true }),
  withdrawTransaction: (id: Id, reason?: string) =>
    request<SaleTransaction>(`/transactions/${id}/withdraw`, { method: "POST", body: { reason }, auth: true }),
  withdrawalRights: (id: Id) => request<WithdrawalRights>(`/transactions/${id}/withdrawal-rights`, { auth: true }),
  reviewTransaction: (id: Id, rating: number, text: string) =>
    request<Review>(`/transactions/${id}/review`, { method: "POST", body: { rating, text }, auth: true }),

  // ---------- hodnocení a námitky ----------
  respondToReview: (reviewId: Id, text: string) =>
    request<Review>(`/reviews/${reviewId}/response`, { method: "POST", body: { text }, auth: true }),
  disputeReview: (reviewId: Id, reason: string) =>
    request<Dispute>(`/reviews/${reviewId}/dispute`, { method: "POST", body: { reason }, auth: true }),

  // ---------- chat ----------
  conversations: () => request<Page<Conversation>>("/chat/conversations", { auth: true }),
  conversationSummary: () =>
    request<{ data: ConversationSummary[] }>("/chat/conversations/summary", { auth: true })
      .then((r) => r.data ?? []),
  conversation: (listingId: number) =>
    request<Conversation>("/chat/conversations", { method: "POST", body: { listingId }, auth: true }),
  conversationDetail: (conversationId: Id) =>
    request<ConversationDetail>(`/chat/conversations/${conversationId}`, { auth: true }),
  messages: (conversationId: Id, cursor?: number | null) =>
    request<Page<ChatMessage>>(`/chat/conversations/${conversationId}/messages${cursor ? `?cursor=${cursor}` : ""}`, { auth: true }),
  sendMessage: (conversationId: number, bodyText: string) =>
    request<ChatMessage>("/chat/messages", { method: "POST", body: { conversationId, bodyText }, auth: true }),
  sendOffer: (conversationId: number, offerPriceCzk: number, bodyText = "") =>
    request<ChatMessage>("/chat/messages", {
      method: "POST",
      body: { conversationId, bodyText, offerPriceCzk },
      auth: true,
    }),
  acceptOffer: (conversationId: Id, messageId: Id) =>
    request<ConversationDetail>(`/chat/conversations/${conversationId}/offers/${messageId}/accept`, {
      method: "POST",
      body: {},
      auth: true,
    }),
  rejectOffer: (conversationId: Id, messageId: Id) =>
    request<ConversationDetail>(`/chat/conversations/${conversationId}/offers/${messageId}/reject`, {
      method: "POST",
      body: {},
      auth: true,
    }),
  reserveForBuyer: (conversationId: Id) =>
    request<ConversationDetail>(`/chat/conversations/${conversationId}/reserve`, {
      method: "POST",
      body: {},
      auth: true,
    }),
  interestCount: (listingId: number) =>
    request<{ interestCount: number }>(`/chat/interest?listingId=${listingId}`),

  // ---------- moderace ----------
  report: (targetType: string, targetId: Id, reason: string) =>
    request<Report>("/moderation/reports", { method: "POST", body: { targetType, targetId, reason }, auth: true }),

  // ---------- geo ----------
  zipToCoords: (zip: string) => request<GeoPlace>(`/geo/zip?zip=${encodeURIComponent(zip)}`),
  reverseGeocode: (lat: number, lon: number) =>
    request<GeoPlace>(`/geo/reverse?lat=${lat}&lon=${lon}`),

  // ---------- administrace ----------
  adminQueue: (limit = 50) => request<{ data: ModerationReport[] }>(`/admin/moderation/queue?limit=${limit}`, { auth: true }),
  adminReportDetail: (id: Id) =>
    request<ModerationReportDetail>(`/admin/moderation/reports/${id}`, { auth: true }),
  adminDecideReport: (id: Id, decision: "approve" | "remove") =>
    request<ModerationReport>(`/admin/moderation/${id}/${decision}`, { method: "POST", body: {}, auth: true }),
  adminDisputes: (limit = 50) =>
    request<{ data: Dispute[]; openCount: number }>(`/admin/disputes?limit=${limit}`, { auth: true }),
  adminResolveDispute: (id: Id, decision: "uphold" | "reject", note?: string) =>
    request<Dispute>(`/admin/disputes/${id}/resolve`, { method: "POST", body: { decision, note }, auth: true }),
  adminVerifications: () =>
    request<{ data: PendingVerification[] }>("/admin/verifications", { auth: true }),
  adminDecideVerification: (userId: Id, approve: boolean, note?: string) =>
    request<VerificationState>(
      `/admin/verifications/${userId}/${approve ? "approve" : "reject"}`,
      { method: "POST", body: { note }, auth: true }),
  adminAudit: (params: URLSearchParams) =>
    request<Page<AuditEntry>>(`/admin/audit?${params.toString()}`, { auth: true }),
  adminUsers: (params: URLSearchParams) =>
    request<Page<AdminUser>>(`/admin/users?${params.toString()}`, { auth: true }),
  adminBlockUser: (id: Id, reason: string) =>
    request<AdminUser>(`/admin/users/${id}/block`, { method: "POST", body: { reason }, auth: true }),
  adminUnblockUser: (id: Id) =>
    request<AdminUser>(`/admin/users/${id}/unblock`, { method: "POST", auth: true }),
  adminSetRoles: (id: Id, roles: string[]) =>
    request<AdminUser>(`/admin/users/${id}/roles`, { method: "PUT", body: { roles }, auth: true }),
  adminSetRestriction: (id: Id, restricted: boolean) =>
    request<{ userId: number; restricted: boolean }>(`/admin/users/${id}/restriction`,
      { method: "PUT", body: { restricted }, auth: true }),
  adminVerificationDocumentUrl: (userId: Id) =>
    request<{ url: string; expiresInSeconds: number }>(`/admin/verifications/${userId}/document-url`,
      { auth: true }),
  adminDac7Summary: (year: number) => request<Dac7Summary>(`/admin/dac7/summary?year=${year}`, { auth: true }),
};

async function upload<T>(path: string, file: File): Promise<T> {
  const form = new FormData();
  form.append("file", file);
  return request<T>(path, { method: "POST", form, auth: true });
}

/** Velikost fotky z backendu: thumb (karty), medium (detail), full (lightbox). */
export type ImageVariant = "thumb" | "medium" | "full";

/** Veřejná URL obrázku inzerátu (backend drží binární data v `listing_images`). */
export const imageUrl = (listingId: Id, img: { id: number }): string =>
  `${API_URL}/listings/${listingId}/images/${img.id}`;

/**
 * Načte obrázek inzerátu přes fetch s Authorization a vrátí blob URL.
 * Prohlížeč totiž k `<img src>` nedokáže přidat vlastní hlavičku, takže
 * dokončené (neveřejné) inzeráty by jinak dostaly od backendu 404.
 *
 * `variant` volí odvozenou velikost (thumb/medium); full = bez parametru.
 * Backend fallbackuje na menší/full velikost, takže staré fotky bez variant
 * fungují stejně.
 */
export async function fetchListingImageUrl(
  listingId: Id, img: { id: number }, variant?: ImageVariant, retried = false,
): Promise<string> {
  const t = loadTokens();
  const headers: Record<string, string> = {};
  if (t?.token) headers.Authorization = `Bearer ${t.token}`;
  const url = imageUrl(listingId, img)
    + (variant && variant !== "full" ? `?variant=${variant}` : "");
  const res = await fetch(url, { headers, credentials: "include" });

  // Stejně jako u ostatních volání: jednou zkusíme obnovit vypršelý token.
  if (res.status === 401 && !retried) {
    const next = await refreshTokens();
    if (next?.token) return fetchListingImageUrl(listingId, img, variant, true);
  }
  if (!res.ok) throw new ApiError(res.status, `Obrázek se nepodařilo načíst (${res.status}).`);
  return URL.createObjectURL(await res.blob());
}

export const fmtPrice = (n: number): string => formatCzk(n);

export const fmtDate = (iso: string | null | undefined): string =>
  iso ? new Date(iso).toLocaleString("cs-CZ") : "—";

export const fmtDateDay = (iso: string | null | undefined): string =>
  iso ? new Date(iso).toLocaleDateString("cs-CZ") : "—";

/** Zkrátí dlouhý text na jednu větu (např. v seznamu hlášení). */
export const ellipsis = (s: string | null | undefined, max = 80): string =>
  !s ? "" : s.length > max ? `${s.slice(0, max)}…` : s;
