import { useCallback, useEffect, useState, type ReactElement } from "react";
import { Link, useParams } from "react-router-dom";
import { api, fmtDateDay } from "../api";
import { toast, toastError } from "../components/toast";
import { useAuth } from "../auth";
import type { Rating, Review, UserProfile } from "../types";
import {
  SellerBadges, Stars, VerifiedReview,
} from "../components/widgets";

/** Veřejný profil: hodnocení jako prodejce i kupující, odznaky, recenze, odpověď/námitka. */
export default function Profile(): ReactElement {
  const { id } = useParams();
  const { user } = useAuth();
  const profileId = Number(id);
  const [profile, setProfile] = useState<UserProfile | null>(null);
  const [rating, setRating] = useState<Rating | null>(null);
  const [sellerReviews, setSellerReviews] = useState<Review[]>([]);
  const [buyerReviews, setBuyerReviews] = useState<Review[]>([]);
  const [responseDrafts, setResponseDrafts] = useState<Record<number, string>>({});
  const [disputeFor, setDisputeFor] = useState<number | null>(null);
  const [disputeReason, setDisputeReason] = useState("");

  const load = useCallback(async () => {
    try {
      setProfile(await api.profile(profileId));
    } catch {
      setProfile(null);
    }
    try {
      setRating(await api.rating(profileId));
    } catch {
      setRating(null);
    }
    const [seller, buyer] = await Promise.all([
      api.reviewsOfUser(profileId, "seller").catch(() => ({ data: [] as Review[], nextCursor: null })),
      api.reviewsOfUser(profileId, "buyer").catch(() => ({ data: [] as Review[], nextCursor: null })),
    ]);
    setSellerReviews(seller.data ?? []);
    setBuyerReviews(buyer.data ?? []);
  }, [profileId]);

  useEffect(() => {
    void load();
  }, [load]);

  if (!profile) {
    return (
      <div className="container mx-auto px-4 py-10">
        <p className="text-gray-500">Načítám…</p>
      </div>
    );
  }

  const sendDispute = async (reviewId: number) => {
    if (disputeReason.trim().length < 10) {
      toast("Napište důvod námitky (alespoň 10 znaků).", "error");
      return;
    }
    try {
      await api.disputeReview(reviewId, disputeReason.trim());
      setDisputeFor(null);
      setDisputeReason("");
      await load();
      toast("Námitka odeslána. Administrátor ji posoudí.", "success");
    } catch (e) {
      toastError(e);
    }
  };

  const renderReview = (r: Review): ReactElement => (
    <div key={r.id}>
      <VerifiedReview review={r} />

      {user && user.id === r.revieweeId && !r.responseText && (
        <div className="flex gap-2 mt-2 ml-4">
          <input
            value={responseDrafts[r.id] ?? ""}
            onChange={(e) => setResponseDrafts((d) => ({ ...d, [r.id]: e.target.value }))}
            placeholder="Vaše odpověď (1×)…"
            className="flex-1 border border-gray-300 rounded px-3 py-1.5 text-sm"
          />
          <button
            onClick={() => {
              void api
                .respondToReview(r.id, (responseDrafts[r.id] ?? "").trim())
                .then(load)
                .catch((e: Error) => toastError(e));
            }}
            className="border border-navy text-navy rounded px-3 py-1.5 text-sm font-semibold hover:bg-navy hover:text-white"
          >
            Odpovědět
          </button>
        </div>
      )}

      {user && user.id === r.revieweeId && r.disputeStatus !== "open" && (
        <div className="ml-4 mt-2">
          <button
            onClick={() => setDisputeFor(disputeFor === r.id ? null : r.id)}
            className="text-xs text-gray-500 hover:text-brand font-medium"
          >
            ⚖️ Ohradit se proti tomuto hodnocení
          </button>
          {disputeFor === r.id && (
            <div className="mt-2 border border-gray-200 rounded-lg p-3 bg-gray-50 flex flex-col gap-2">
              <p className="text-xs text-gray-600">
                Námitku posoudí administrátor. Po jejím potvrzení se recenze odstraní a nepočítá
                se do hodnocení.
              </p>
              <textarea
                value={disputeReason}
                onChange={(e) => setDisputeReason(e.target.value)}
                rows={3}
                maxLength={1000}
                placeholder="Proč považujete hodnocení za nespravedlivé? (min. 10 znaků)"
                className="w-full border border-gray-300 rounded px-3 py-2 text-sm"
              />
              <button
                onClick={() => void sendDispute(r.id)}
                className="self-start bg-navy hover:bg-navydeep text-white rounded px-4 py-1.5 text-sm font-semibold"
              >
                Podat námitku
              </button>
            </div>
          )}
        </div>
      )}

      {r.disputeStatus === "upheld" && (
        <p className="text-xs text-gray-400 ml-4 mt-1">
          Námitka byla potvrzena — {fmtDateDay(r.createdAt)}
        </p>
      )}
    </div>
  );

  const sellerAvg = rating?.sellerAverage ?? rating?.average ?? 0;
  const sellerCount = rating?.sellerCount ?? rating?.count ?? 0;
  const buyerAvg = rating?.buyerAverage ?? 0;
  const buyerCount = rating?.buyerCount ?? 0;

  return (
    <div className="container mx-auto px-4 py-10 max-w-3xl">
      <h1 className="text-3xl font-bold text-navydeep">{profile.displayName}</h1>

      <div className="mt-2 flex items-center gap-3 flex-wrap">
        <SellerBadges userId={profileId} />
      </div>

      <div className="mt-4 grid grid-cols-1 sm:grid-cols-2 gap-3">
        <div className="rounded-lg border border-gray-200 bg-white px-4 py-3">
          <p className="text-xs font-semibold uppercase tracking-wide text-gray-500">Hodnocení jako prodejce</p>
          {sellerCount > 0 ? (
            <p className="mt-1 flex items-center gap-2 text-sm">
              <Stars rating={sellerAvg} />
              <span className="text-gray-500">({sellerCount}×)</span>
            </p>
          ) : (
            <p className="mt-1 text-sm text-gray-500">Zatím bez hodnocení prodeje.</p>
          )}
        </div>
        <div className="rounded-lg border border-gray-200 bg-white px-4 py-3">
          <p className="text-xs font-semibold uppercase tracking-wide text-gray-500">Hodnocení jako kupující</p>
          {buyerCount > 0 ? (
            <p className="mt-1 flex items-center gap-2 text-sm">
              <Stars rating={buyerAvg} />
              <span className="text-gray-500">({buyerCount}×)</span>
            </p>
          ) : (
            <p className="mt-1 text-sm text-gray-500">Zatím bez hodnocení nákupu.</p>
          )}
        </div>
      </div>

      <p className="text-xs text-gray-500 mt-2">
        Na bazaru od {fmtDateDay(profile.createdAt)}
      </p>

      <h2 className="text-xl font-bold text-navydeep mt-8 mb-3">Recenze jako prodejce</h2>
      <div className="flex flex-col gap-3">
        {sellerReviews.map(renderReview)}
        {!sellerReviews.length && <p className="text-sm text-gray-500">Zatím žádné viditelné recenze prodeje.</p>}
      </div>

      <h2 className="text-xl font-bold text-navydeep mt-8 mb-3">Recenze jako kupující</h2>
      <div className="flex flex-col gap-3">
        {buyerReviews.map(renderReview)}
        {!buyerReviews.length && <p className="text-sm text-gray-500">Zatím žádné viditelné recenze nákupů.</p>}
      </div>

      {user?.id === profileId && (
        <p className="mt-6 text-sm text-gray-600 flex flex-wrap items-center gap-2">
          {sellerCount > 0 ? (
            <>Vaše hodnocení: <Stars rating={sellerAvg} /> <span>{sellerCount}× jako prodejce</span></>
          ) : (
            <span>Zatím bez hodnocení prodeje</span>
          )}
          <span>·</span>
          {buyerCount > 0 ? (
            <><Stars rating={buyerAvg} /> <span>{buyerCount}× jako kupující</span></>
          ) : (
            <span>zatím bez hodnocení nákupů</span>
          )}
          <Link to="/obchody" className="text-brand font-semibold hover:underline">
            Přehled obchodů →
          </Link>
        </p>
      )}

      <p className="mt-6 text-xs text-gray-400">
        Prodejce zveřejňuje jen město, nikoli přesnou adresu. Přesnou polohu lze zobrazit pouze
        s jeho souhlasem při vložení inzerátu.
      </p>
    </div>
  );
}
