import {
  useCallback, useEffect, useRef, useState, type ReactElement,
} from "react";
import { useFocusTrap } from "../components/useFocusTrap";
import { Link } from "react-router-dom";
import { api, fmtDateDay, fmtPrice } from "../api";
import { useAuth } from "../auth";
import { useAlerts } from "../alerts";
import type {
  DealOverview, Reservation, ReservationStatus, SaleTransaction, WithdrawalRights,
} from "../types";
import { ErrorBox } from "./Auth";
import { Stars, bustUserCaches, formatRating } from "../components/widgets";

type Role = "all" | "buyer" | "seller";

const HISTORY_LABEL: Record<SaleTransaction["status"], string> = {
  completed: "Dokončeno",
  withdrawn: "Odstoupeno od smlouvy",
};

const HISTORY_STYLE: Record<SaleTransaction["status"], string> = {
  completed: "bg-green-50 border-green-200 text-green-800",
  withdrawn: "bg-amber-50 border-amber-200 text-amber-800",
};

const RESERVATION_LABEL: Record<ReservationStatus, string> = {
  pending: "Čeká na potvrzení prodejcem",
  confirmed: "Rezervováno – čeká na předání",
  cancelled: "Zrušeno",
  expired: "Vypršelo",
  completed: "Dokončeno",
};

const RESERVATION_STYLE: Record<ReservationStatus, string> = {
  pending: "bg-amber-50 border-amber-200 text-amber-900",
  confirmed: "bg-blue-50 border-blue-200 text-navydeep",
  cancelled: "bg-gray-100 border-gray-200 text-gray-600",
  expired: "bg-gray-100 border-gray-200 text-gray-600",
  completed: "bg-green-50 border-green-200 text-green-800",
};

function Stat({ label, value, hint }: { label: string; value: string; hint?: string }): ReactElement {
  return (
    <div className="border border-gray-200 rounded-lg px-3 py-2 bg-white">
      <p className="text-xs text-gray-500">{label}</p>
      <p className="text-lg font-bold text-navydeep">{value}</p>
      {hint && <p className="text-[11px] text-gray-400">{hint}</p>}
    </div>
  );
}

/**
 * Moje obchody: aktivní rezervace (čekající/potvrzené) a historie skutečných
 * obchodů (dokončené/odstoupené). Přehled prodejů/nákupů a hodnocení zůstává.
 */
export default function Deals(): ReactElement {
  const { user } = useAuth();
  const { refresh } = useAlerts();
  const [role, setRole] = useState<Role>("all");
  const [reservations, setReservations] = useState<Reservation[]>([]);
  const [items, setItems] = useState<SaleTransaction[]>([]);
  const [overview, setOverview] = useState<DealOverview | null>(null);
  const [rights, setRights] = useState<Record<number, WithdrawalRights>>({});
  const [reviewFor, setReviewFor] = useState<number | null>(null);
  const [reviewStars, setReviewStars] = useState(5);
  const [reviewText, setReviewText] = useState("");
  const [withdrawFor, setWithdrawFor] = useState<number | null>(null);
  const [withdrawReason, setWithdrawReason] = useState("");
  const withdrawDialogRef = useRef<HTMLDivElement>(null);
  useFocusTrap(withdrawFor !== null, withdrawDialogRef);
  const [msg, setMsg] = useState("");
  const [err, setErr] = useState("");
  const [loading, setLoading] = useState(true);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      const [res, tx, ov] = await Promise.all([
        api.myReservations(role),
        api.myTransactions(role),
        api.dealOverview(),
      ]);
      setReservations(res.data ?? []);
      setItems(tx.data ?? []);
      setOverview(ov);

      // Právo odstoupení stojí za dotaz na každou dokončenou koupi od obchodníka.
      const candidates = (tx.data ?? []).filter(
        (t) => t.status === "completed" && t.role === "buyer" && t.sellerType === "trader",
      );
      const entries = await Promise.all(
        candidates.map(async (t) => {
          try {
            return [t.id, await api.withdrawalRights(t.id)] as const;
          } catch {
            return [t.id, null] as const;
          }
        }),
      );
      const map: Record<number, WithdrawalRights> = {};
      for (const [id, r] of entries) if (r) map[id] = r;
      setRights(map);
    } catch (e) {
      setErr((e as Error).message);
    } finally {
      setLoading(false);
    }
  }, [role]);

  useEffect(() => {
    if (!user) return;
    void load();
  }, [user, load]);

  if (!user) {
    return (
      <div className="container mx-auto px-4 py-10 max-w-3xl">
        <p className="text-gray-700">
          Přihlaste se, abyste viděli své obchody.{" "}
          <Link to="/prihlaseni" className="text-brand font-semibold">
            Přihlásit
          </Link>
        </p>
      </div>
    );
  }

  const act = async (fn: () => Promise<unknown>, success: string) => {
    setErr("");
    setMsg("");
    try {
      await fn();
      setMsg(success);
      await load();
      await refresh();
    } catch (e) {
      setErr((e as Error).message);
    }
  };

  const submitReview = async (id: number) => {
    if (!reviewText.trim()) {
      setErr("Text recenze je povinný.");
      return;
    }
    await act(() => api.reviewTransaction(id, reviewStars, reviewText.trim()), "Recenze odeslána.");
    const tx = items.find((t) => t.id === id);
    if (tx) bustUserCaches(tx.role === "buyer" ? tx.sellerId : tx.buyerId);
    setReviewFor(null);
    setReviewText("");
    setReviewStars(5);
  };

  const confirmWithdraw = async () => {
    if (withdrawFor === null) return;
    const id = withdrawFor;
    const reason = withdrawReason.trim() || undefined;
    setWithdrawFor(null);
    setWithdrawReason("");
    await act(
      () => api.withdrawTransaction(id, reason),
      "Odstoupení zaznamenáno. Prodejce byl informován.",
    );
  };

  const seller = overview?.asSeller;
  const buyer = overview?.asBuyer;

  return (
    <div className="container mx-auto px-4 py-10 max-w-4xl flex flex-col gap-6">
      <h1 className="text-3xl font-bold text-navydeep">Moje obchody</h1>
      {msg && <p className="bg-green-50 border border-green-200 text-green-800 rounded px-3 py-2 text-sm">{msg}</p>}
      <ErrorBox message={err} />

      {overview && (
        <div className="grid grid-cols-2 sm:grid-cols-3 md:grid-cols-5 gap-3">
          <Stat
            label="Prodeje (dokončeno)"
            value={String(seller?.completed ?? 0)}
            hint={`obrat ${fmtPrice(seller?.revenueCzk ?? 0)}`}
          />
          <Stat
            label="Hodnocení prodejce"
            value={seller?.ratingCount ? formatRating(seller.ratingAverage) : "—"}
            hint={seller?.ratingCount ? `${seller.ratingCount}× hodnocení` : "zatím bez hodnocení"}
          />
          <Stat
            label="Hodnocení kupujícího"
            value={buyer?.ratingCount ? formatRating(buyer.ratingAverage) : "—"}
            hint={buyer?.ratingCount ? `${buyer.ratingCount}× hodnocení` : "zatím bez hodnocení"}
          />
          <Stat label="Čeká na dokončení" value={String(seller?.reserved ?? 0)} hint="aktivní rezervace" />
          <Stat label="Nákupy" value={String(buyer?.completed ?? 0)} hint={`${buyer?.reserved ?? 0} v rezervaci`} />
        </div>
      )}

      {seller && (seller.completed > 0 || seller.ratingCount > 0) && (
        <p className="text-sm text-gray-600 flex items-center gap-2">
          Vaše hodnocení prodejce:{" "}
          {seller.ratingCount > 0 ? (
            <>
              <Stars rating={seller.ratingAverage} />
              <span className="text-gray-500">({seller.ratingCount}×)</span>
            </>
          ) : (
            <span className="text-gray-500">zatím bez hodnocení</span>
          )}
          {seller.withdrawn > 0 && (
            <span className="text-gray-400">· {seller.withdrawn}× odstoupeno spotřebitelem</span>
          )}
        </p>
      )}

      <div className="flex gap-2">
        {(
          [
            ["all", "Vše"],
            ["buyer", "Nákupy"],
            ["seller", "Prodeje"],
          ] as const
        ).map(([r, label]) => (
          <button
            key={r}
            onClick={() => setRole(r)}
            className={`rounded px-4 py-1.5 text-sm font-semibold border ${
              role === r
                ? "bg-navy text-white border-navy"
                : "border-gray-300 text-gray-700 hover:border-navy"
            }`}
          >
            {label}
          </button>
        ))}
      </div>

      {loading && <p className="text-gray-500">Načítám…</p>}

      {!loading && !reservations.length && !items.length && (
        <div className="bg-white border border-gray-200 rounded-xl p-8 text-center">
          <p className="font-semibold">Zatím tu žádné obchody</p>
          <p className="text-sm text-gray-500 mt-1 mb-4">
            Rezervujte inzerát tlačítkem „Koupit nyní“ nebo nabídněte prodejci svou cenu.
          </p>
          <Link to="/" className="inline-block bg-navy hover:bg-navydeep text-white rounded px-6 py-2 text-sm font-semibold">
            Procházet inzeráty
          </Link>
        </div>
      )}

      {!loading && reservations.length > 0 && (
        <section className="flex flex-col gap-3">
          <h2 className="text-xl font-bold text-navydeep">Aktivní rezervace</h2>
          {reservations.map((r) => (
            <div key={r.id} className="bg-white border border-gray-200 rounded-xl p-4 flex flex-col gap-3">
              <div className="flex flex-wrap items-start justify-between gap-2">
                <div className="min-w-0">
                  <Link to={`/inzerat/${r.listingId}`} className="font-semibold hover:text-navy truncate block">
                    {r.listingTitle || `inzerát #${r.listingId}`}
                  </Link>
                  <p className="text-xs text-gray-500">
                    {r.role === "buyer" ? "Nákup" : "Prodej"} · {fmtPrice(r.priceCzk)}
                    {r.expiresAt && ` · platí do ${fmtDateDay(r.expiresAt)}`}
                  </p>
                </div>
                <span className={`text-xs font-semibold rounded px-2 py-0.5 border shrink-0 ${RESERVATION_STYLE[r.status]}`}>
                  {RESERVATION_LABEL[r.status]}
                </span>
              </div>

              <div className="flex flex-wrap gap-2">
                {r.status === "pending" && r.role === "seller" && (
                  <button
                    onClick={() => void act(() => api.confirmReservation(r.id), "Rezervace potvrzena.")}
                    className="bg-brand hover:bg-branddark text-white rounded px-3 py-1.5 text-sm font-semibold"
                  >
                    Potvrdit rezervaci
                  </button>
                )}
                {r.status === "confirmed" && (
                  <button
                    onClick={() => void act(() => api.completeReservation(r.id), "Obchod dokončen.")}
                    className="bg-brand hover:bg-branddark text-white rounded px-3 py-1.5 text-sm font-semibold"
                  >
                    {r.role === "seller" ? "Dokončit prodej" : "Potvrdit předání"}
                  </button>
                )}
                {(r.status === "pending" || r.status === "confirmed") && (
                  <button
                    onClick={() => void act(() => api.cancelReservation(r.id), "Rezervace zrušena.")}
                    className="border border-gray-300 rounded px-3 py-1.5 text-sm font-medium hover:border-brand"
                  >
                    Zrušit rezervaci
                  </button>
                )}
              </div>
            </div>
          ))}
        </section>
      )}

      {!loading && items.length > 0 && (
        <section className="flex flex-col gap-3">
          <h2 className="text-xl font-bold text-navydeep">Historie obchodů</h2>
          {items.map((t) => {
            const right = rights[t.id];
            return (
              <div key={t.id} className="bg-white border border-gray-200 rounded-xl p-4 flex flex-col gap-3">
                <div className="flex flex-wrap items-start justify-between gap-2">
                  <div className="min-w-0">
                    <Link to={`/inzerat/${t.listingId}`} className="font-semibold hover:text-navy truncate block">
                      {t.listingTitle || `inzerát #${t.listingId}`}
                    </Link>
                    <p className="text-xs text-gray-500">
                      {t.role === "buyer" ? "Nákup" : "Prodej"} · {fmtPrice(t.priceCzk)}
                      {t.completedAt && ` · dokončeno ${fmtDateDay(t.completedAt)}`}
                    </p>
                  </div>
                  <span className={`text-xs font-semibold rounded px-2 py-0.5 border shrink-0 ${HISTORY_STYLE[t.status]}`}>
                    {HISTORY_LABEL[t.status]}
                  </span>
                </div>

                <div className="flex flex-wrap gap-2">
                  {t.status === "completed" && !(t.hasMyReview ?? t.hasReview) && (
                    <button
                      onClick={() => setReviewFor(reviewFor === t.id ? null : t.id)}
                      className="border border-navy text-navy rounded px-3 py-1.5 text-sm font-semibold hover:bg-navy hover:text-white"
                    >
                      {t.role === "buyer" ? "⭐ Ohodnotit prodejce" : "⭐ Ohodnotit kupujícího"}
                    </button>
                  )}

                  {(t.hasMyReview ?? t.hasReview) && (
                    <span className="text-xs text-green-700 self-center">✓ váš obchod je ohodnocen</span>
                  )}

                  {right?.eligible && (
                    <button
                      onClick={() => { setWithdrawReason(""); setWithdrawFor(t.id); }}
                      className="border border-amber-500 text-amber-800 rounded px-3 py-1.5 text-sm font-semibold hover:bg-amber-500 hover:text-white"
                      title={right.explanationCs}
                    >
                      Odstoupit od smlouvy (do {fmtDateDay(right.deadline)})
                    </button>
                  )}
                </div>

                {right?.applies && !right.eligible && t.status === "completed" && (
                  <p className="text-xs text-gray-500">{right.explanationCs}</p>
                )}

                {reviewFor === t.id && (
                  <div className="border border-gray-200 rounded-lg p-3 bg-gray-50 flex flex-col gap-2">
                    <p className="text-sm font-semibold">
                      {t.role === "buyer" ? "Ohodnotit prodejce" : "Ohodnotit kupujícího"}
                    </p>
                    <div className="flex gap-1">
                      {[1, 2, 3, 4, 5].map((n) => (
                        <button
                          key={n}
                          type="button"
                          onClick={() => setReviewStars(n)}
                          aria-label={`${n} hvězdiček`}
                          className={`text-2xl leading-none ${n <= reviewStars ? "text-amber-500" : "text-gray-300"}`}
                        >
                          ★
                        </button>
                      ))}
                    </div>
                    <textarea
                      value={reviewText}
                      onChange={(e) => setReviewText(e.target.value)}
                      rows={3}
                      maxLength={2000}
                      placeholder={t.role === "buyer"
                        ? "Jaký byl obchod? (rychlost, férovost, stav zboží)"
                        : "Jaký byl kupující? (komunikace, předání, spolehlivost)"}
                      className="w-full border border-gray-300 rounded px-3 py-2 text-sm"
                    />
                    <div className="flex gap-2">
                      <button
                        onClick={() => void submitReview(t.id)}
                        className="bg-navy hover:bg-navydeep text-white rounded px-4 py-1.5 text-sm font-semibold"
                      >
                        Odeslat recenzi
                      </button>
                      <button
                        onClick={() => setReviewFor(null)}
                        className="border border-gray-300 rounded px-4 py-1.5 text-sm"
                      >
                        Zrušit
                      </button>
                    </div>
                  </div>
                )}
              </div>
            );
          })}
        </section>
      )}

      {withdrawFor !== null && (
        <div
          className="fixed inset-0 z-50 flex items-center justify-center bg-black/50 p-4"
          onClick={() => setWithdrawFor(null)}
        >
          <div
            ref={withdrawDialogRef}
            role="dialog"
            aria-modal="true"
            aria-label="Odstoupení od smlouvy"
            className="bg-white rounded-lg max-w-md w-full p-5 flex flex-col gap-3"
            onClick={(e) => e.stopPropagation()}
          >
            <h2 className="text-lg font-bold text-navydeep">Odstoupit od smlouvy?</h2>
            <p className="text-sm text-gray-600">
              Obchod bude označen jako odstoupený a inzerát se vrátí do nabídky.
              Důvod je nepovinný.
            </p>
            <label className="text-sm font-semibold" htmlFor="withdraw-reason">
              Důvod (nepovinné)
            </label>
            <textarea
              data-autofocus
              id="withdraw-reason"
              value={withdrawReason}
              onChange={(e) => setWithdrawReason(e.target.value)}
              rows={3}
              maxLength={500}
              className="w-full border border-gray-300 rounded px-3 py-2 text-sm"
            />
            <div className="flex flex-wrap gap-2 justify-end">
              <button
                onClick={() => setWithdrawFor(null)}
                className="border border-gray-300 rounded px-4 py-1.5 text-sm font-semibold"
              >
                Zrušit
              </button>
              <button
                onClick={() => void confirmWithdraw()}
                className="bg-amber-600 hover:bg-amber-700 text-white rounded px-4 py-1.5 text-sm font-semibold"
              >
                Odstoupit od smlouvy
              </button>
            </div>
          </div>
        </div>
      )}
    </div>
  );
}
