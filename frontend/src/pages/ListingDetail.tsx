import {
  useCallback, useEffect, useRef, useState, type ReactElement,
} from "react";
import { useFocusTrap } from "../components/useFocusTrap";
import { Link, useNavigate, useParams } from "react-router-dom";
import { api, fmtPrice, imageUrl } from "../api";
import { parseCzkInput, PRICE_MIN } from "../money";
import { toast, toastError } from "../components/toast";
import { ConfirmDialog } from "../components/Dialogs";
import { useAuth } from "../auth";
import type { Listing, Review, SaleTransaction } from "../types";
import { Placeholder } from "../components/ListingCard";
import ListingImage from "../components/ListingImage";
import { useFav } from "../components/favs";
import ListingMap from "../components/ListingMap";
import { InterestBadge, bustInterest, useInterestCount } from "../components/interest";
import { pushRecent } from "../components/recent";
import { copyLink, lensSearchByUrl, lensUploadUrl, whatsappShareUrl } from "../components/share";
import {
  SellerBadges, SellerRating, VerifiedReview, WithdrawalBanner,
} from "../components/widgets";
import { offerMessage, reserveMessage } from "../components/listingActions";
import { catLabel, listingStatusLabel } from "../components/options";

export default function ListingDetail(): ReactElement {
  const { id } = useParams();
  const { user } = useAuth();
  const nav = useNavigate();
  const [item, setItem] = useState<Listing | null>(null);
  const [active, setActive] = useState(0);
  const [reviews, setReviews] = useState<Review[]>([]);
  const [error, setError] = useState("");
  const [fav, flip] = useFav(Number(id));
  const [reportReason, setReportReason] = useState("");
  const [reviewText, setReviewText] = useState("");
  const [reviewRating, setReviewRating] = useState(5);
  const [eligibleTx, setEligibleTx] = useState<SaleTransaction[]>([]);
  const [chosenTx, setChosenTx] = useState("");
  const [responseDrafts, setResponseDrafts] = useState<Record<number, string>>({});
  const [disputeFor, setDisputeFor] = useState<number | null>(null);
  const [disputeReason, setDisputeReason] = useState("");
  const [lightbox, setLightbox] = useState(false);
  const [confirmDelete, setConfirmDelete] = useState(false);
  const lightboxRef = useRef<HTMLDivElement>(null);
  useFocusTrap(lightbox, lightboxRef);
  const [copied, setCopied] = useState(false);
  const [offerPrice, setOfferPrice] = useState("");
  const [offerBusy, setOfferBusy] = useState(false);
  const interest = useInterestCount(item?.id ?? null);

  const load = useCallback(async () => {
    try {
      const data = await api.listing(Number(id));
      setItem(data);
      pushRecent(data.id);
      const rev = await api
        .reviewsOfUser(data.sellerId, "seller")
        .catch(() => ({ data: [] as Review[], nextCursor: null }));
      setReviews(rev.data ?? []);
    } catch (e) {
      setError((e as Error).message);
    }
  }, [id]);

  /** Moje dokončené nákupy tohoto inzerátu bez recenze — výběr místo ručního ID. */
  const loadEligible = useCallback(async (listingId: number, buyerId: number) => {
    try {
      const d = await api.myTransactions("buyer");
      const list = (d.data ?? []).filter(
        (t) => t.buyerId === buyerId && t.listingId === listingId && t.status === "completed"
          && !(t.hasMyReview ?? t.hasReview),
      );
      setEligibleTx(list);
      if (list.length === 1) setChosenTx(String(list[0].id));
    } catch {
      /* nepřihlášený nebo chyba — sekce se skryje */
    }
  }, []);

  useEffect(() => {
    void load();
    setActive(0);
    setLightbox(false);
  }, [load]);

  useEffect(() => {
    if (user && item && user.id !== item.sellerId) void loadEligible(item.id, user.id);
    else {
      setEligibleTx([]);
      setChosenTx("");
    }
  }, [user, item, loadEligible]);

  // Galerie: šipky a Escape ve fullscreen náhledu (nutné před early-returny).
  useEffect(() => {
    if (!lightbox) return;
    const count = (item?.images ?? []).length;
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") setLightbox(false);
      if (e.key === "ArrowRight") setActive((a) => (a + 1) % Math.max(1, count));
      if (e.key === "ArrowLeft") setActive((a) => (a - 1 + Math.max(1, count)) % Math.max(1, count));
    };
    document.addEventListener("keydown", onKey);
    return () => document.removeEventListener("keydown", onKey);
  }, [lightbox, item]);

  if (error) {
    return (
      <div className="container mx-auto px-4 py-10">
        <p className="text-brand">{error}</p>
      </div>
    );
  }
  if (!item) {
    return (
      <div className="container mx-auto px-4 py-10">
        <p className="text-gray-500">Načítám…</p>
      </div>
    );
  }

  const images = item.images ?? [];
  const isOwner = !!user && user.id === item.sellerId;
  const isActive = item.status === "active";
  const statusText = listingStatusLabel(item.status || "active");
  const reservedByOther = isActive && !!item.reserved && !item.reservedForMe;

  const guard = (): boolean => {
    if (user) return true;
    nav("/prihlaseni");
    return false;
  };

  const buy = async () => {
    if (!guard()) return;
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
  };

  const contact = async () => {
    if (!guard()) return;
    try {
      const conv = await api.conversation(item.id);
      bustInterest(item.id);
      nav(`/chat/${conv.id}`);
    } catch (e) {
      toastError(e);
    }
  };

  /** Nabídnout cenu: konverzace + zpráva s nabízenou částkou. */
  const makeOffer = async () => {
    if (!guard()) return;
    const price = parseCzkInput(offerPrice);
    if (price == null || price < PRICE_MIN) {
      toast("Zadejte nabízenou cenu v Kč (např. 1999,90).", "error");
      return;
    }
    setOfferBusy(true);
    try {
      const conv = await api.conversation(item.id);
      bustInterest(item.id);
      await api.sendOffer(conv.id, price, offerMessage(item, price));
      nav(`/chat/${conv.id}`);
    } catch (e) {
      toastError(e);
    } finally {
      setOfferBusy(false);
    }
  };

  const share = async () => {
    const ok = await copyLink(window.location.href);
    setCopied(ok);
    setTimeout(() => setCopied(false), 2000);
  };

  const remove = async () => {
    try {
      await api.deleteListing(item.id);
      nav("/");
    } catch (e) {
      toastError(e);
    }
  };

  const report = async () => {
    if (!guard()) return;
    if (!reportReason.trim()) {
      toast("Napište důvod hlášení.", "error");
      return;
    }
    try {
      await api.report("listing", item.id, reportReason.trim());
      setReportReason("");
      toast("Hlášení odesláno. Děkujeme.", "success");
    } catch (e) {
      toastError(e);
    }
  };

  const sendReview = async () => {
    if (!chosenTx) {
      toast("Vyberte nákup.", "error");
      return;
    }
    if (!reviewText.trim()) {
      toast("Napište text recenze.", "error");
      return;
    }
    try {
      await api.reviewTransaction(Number(chosenTx), reviewRating, reviewText.trim());
      setReviewText("");
      await load();
      if (user) await loadEligible(item.id, user.id);
    } catch (e) {
      toastError(e);
    }
  };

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

  return (
    <div className="bg-creamdark">
      <div className="container mx-auto px-4 lg:px-8 py-10 max-w-6xl">
        <div className="flex flex-col md:flex-row gap-8 lg:gap-12">
          <div className="w-full md:w-[55%] lg:w-[60%] min-w-0 flex flex-col gap-4">
            <div className="relative w-full bg-[#ebe7df] rounded-xl overflow-hidden aspect-[4/3]">
              {images.length ? (
                <>
                  <button
                    onClick={() => setLightbox(true)}
                    className="w-full h-full block"
                    title="Zvětšit (šipky / Esc)"
                  >
                    <ListingImage
                      listingId={item.id}
                      image={images[active] ?? images[0]}
                      variant="medium"
                      alt={item.title}
                      className="w-full h-full object-cover"
                    />
                  </button>
                  {images.length > 1 && (
                    <>
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          setActive((a) => (a - 1 + images.length) % images.length);
                        }}
                        aria-label="Předchozí fotka"
                        className="absolute left-2 top-1/2 -translate-y-1/2 w-10 h-10 rounded-full bg-white/85 hover:bg-white text-navydeep text-2xl font-bold shadow flex items-center justify-center"
                      >
                        ‹
                      </button>
                      <button
                        type="button"
                        onClick={(e) => {
                          e.stopPropagation();
                          setActive((a) => (a + 1) % images.length);
                        }}
                        aria-label="Další fotka"
                        className="absolute right-2 top-1/2 -translate-y-1/2 w-10 h-10 rounded-full bg-white/85 hover:bg-white text-navydeep text-2xl font-bold shadow flex items-center justify-center"
                      >
                        ›
                      </button>
                      <span className="absolute bottom-2 right-2 rounded bg-black/55 text-white text-xs px-2 py-0.5">
                        {active + 1} / {images.length}
                      </span>
                    </>
                  )}
                </>
              ) : (
                <Placeholder />
              )}
            </div>
            {images.length > 1 && (
              <div className="grid grid-cols-3 sm:grid-cols-4 gap-2 sm:gap-3">
                {images.slice(1).map((t, idx) => {
                  const i = idx + 1;
                  return (
                    <button
                      key={t.id}
                      onClick={() => setActive(i)}
                      aria-label={`Fotka ${i + 1}`}
                      className={`w-full min-w-0 aspect-[4/3] bg-[#ebe7df] rounded-lg overflow-hidden border-2 ${
                        i === active ? "border-navydeep" : "border-transparent hover:border-gray-400"
                      }`}
                    >
                      <ListingImage
                        listingId={item.id}
                        image={t}
                        variant="thumb"
                        alt=""
                        className="w-full h-full object-cover"
                      />
                    </button>
                  );
                })}
              </div>
            )}
          </div>

          <div className="w-full md:w-[45%] lg:w-[40%] flex flex-col min-w-0 pt-2 md:pt-4">
            <h1 className="text-3xl md:text-4xl font-bold text-navydeep leading-tight [overflow-wrap:anywhere] mb-2">
              {item.title}
            </h1>
            <div className="mb-4 rounded-lg border border-gray-200 bg-white/70 px-4 py-3 text-[16px] leading-relaxed text-gray-800 whitespace-pre-wrap [overflow-wrap:anywhere]">
              {item.description}
            </div>
            <div className="mb-4 flex flex-wrap items-center gap-2">
              <InterestBadge count={interest} />
              {!isActive && (
                <span className="inline-flex items-center gap-1 text-xs font-semibold text-gray-700 bg-gray-200 border border-gray-300 rounded-full px-2.5 py-0.5">
                  {statusText}
                </span>
              )}
              {isActive && item.reserved && (
                <span className="inline-flex items-center gap-1 text-xs font-semibold text-navydeep bg-blue-50 border border-blue-300 rounded-full px-2.5 py-0.5">
                  🔒 {isOwner
                    ? `Rezervováno pro ${item.reservedBuyerName || "kupce"}`
                    : item.reservedForMe
                      ? "Rezervováno pro vás"
                      : "Rezervováno"}
                </span>
              )}
            </div>
            <div className="mb-4 flex flex-wrap gap-x-4 gap-y-1 text-sm text-gray-700">
              <span>Stav: <span className="font-semibold text-gray-900">{item.condition}</span></span>
              <span>Kategorie: <span className="font-semibold text-gray-900">{catLabel(item.category)}</span></span>
              <span>Lokalita: <span className="font-semibold text-gray-900">{item.city}</span></span>
            </div>
            <div className="text-5xl font-bold text-navydeep mb-8">{fmtPrice(item.priceCzk)}</div>

            {!isOwner ? (
              isActive ? (
              <div className="flex flex-col gap-3 w-full mb-4">
                <button
                  onClick={() => void buy()}
                  disabled={reservedByOther}
                  className="w-full bg-brand hover:bg-branddark text-white rounded-lg py-3.5 text-lg font-semibold shadow-sm disabled:opacity-50 disabled:cursor-not-allowed"
                >
                  {reservedByOther
                    ? "Rezervováno jiným kupcem"
                    : item.reservedForMe
                      ? "Rezervováno pro vás · otevřít chat"
                      : "Koupit nyní"}
                </button>
                {reservedByOther && (
                  <p className="text-xs text-gray-600 -mt-1">
                    Inzerát má aktivní rezervaci jiného kupce. Prodejce ji může změnit v chatu;
                    nabídku ceny můžete poslat i tak.
                  </p>
                )}
                <button
                  onClick={() => void flip()}
                  aria-pressed={fav}
                  className={`w-full flex items-center justify-center gap-2 rounded-lg py-2.5 font-semibold shadow-sm border transition-colors ${
                    fav
                      ? "bg-amber-50 border-amber-300 text-amber-700 hover:bg-amber-100"
                      : "bg-white border-gray-300 text-gray-800 hover:border-amber-400 hover:text-amber-700"
                  }`}
                >
                  <span aria-hidden="true" className="text-xl leading-none">{fav ? "★" : "☆"}</span>
                  {fav ? "V oblíbených" : "Přidat do oblíbených"}
                </button>
                <button
                  onClick={() => void contact()}
                  className="w-full border border-navy text-navy rounded-lg py-2.5 font-semibold hover:bg-navy hover:text-white"
                >
                  Napsat prodejci
                </button>
                <div className="flex gap-2">
                  <input
                    value={offerPrice}
                    onChange={(e) => setOfferPrice(e.target.value)}
                    onKeyDown={(e) => {
                      if (e.key === "Enter") {
                        e.preventDefault();
                        void makeOffer();
                      }
                    }}
                    type="text"
                    inputMode="decimal"
                    placeholder="Vaše nabídka (Kč), např. 1999,90"
                    className="flex-1 min-w-0 border border-gray-300 rounded-lg px-3 py-2.5 text-sm focus:outline-none focus:ring-1 focus:ring-navy"
                  />
                  <button
                    onClick={() => void makeOffer()}
                    disabled={offerBusy}
                    className="shrink-0 bg-navy hover:bg-navydeep text-white rounded-lg px-4 py-2.5 font-semibold disabled:opacity-50"
                  >
                    {offerBusy ? "Posílám…" : "Nabídnout cenu"}
                  </button>
                </div>
                <div className="flex flex-wrap gap-2 text-sm">
                  <button
                    onClick={() => void share()}
                    className="border border-gray-300 rounded px-3 py-1.5 hover:border-navy hover:text-navy"
                  >
                    {copied ? "✓ Odkaz zkopírován" : "🔗 Sdílet odkaz"}
                  </button>
                  <a
                    href={whatsappShareUrl(
                      `${item.title} — ${fmtPrice(item.priceCzk)} ${window.location.href}`,
                    )}
                    target="_blank"
                    rel="noreferrer"
                    className="border border-gray-300 rounded px-3 py-1.5 hover:border-navy hover:text-navy"
                  >
                    WhatsApp
                  </a>
                  <a
                    href={images.length
                      ? lensSearchByUrl(imageUrl(item.id, images[0]))
                      : lensUploadUrl()}
                    target="_blank"
                    rel="noreferrer"
                    title="Najít podobné přes Google Lens"
                    className="border border-gray-300 rounded px-3 py-1.5 hover:border-navy hover:text-navy"
                  >
                    Google Lens
                  </a>
                </div>
              </div>
              ) : (
                <div className="flex flex-col gap-3 w-full mb-4">
                  <p className="rounded-lg border border-gray-200 bg-gray-100 px-4 py-3 text-sm text-gray-700">
                    Tento inzerát už není aktivní ({statusText}) — nelze ho koupit ani na něj reagovat.
                  </p>
                  <button
                    onClick={() => void flip()}
                    aria-pressed={fav}
                    className={`w-full flex items-center justify-center gap-2 rounded-lg py-3 text-base font-semibold shadow-sm border ${
                      fav
                        ? "bg-amber-50 border-amber-300 text-amber-700"
                        : "bg-white border-gray-300 text-gray-800 hover:border-amber-400"
                    }`}
                  >
                    <span aria-hidden="true" className="text-xl leading-none">{fav ? "★" : "☆"}</span>
                    {fav ? "V oblíbených" : "Přidat do oblíbených"}
                  </button>
                </div>
              )
            ) : (
              <div className="flex flex-col gap-3 w-full mb-8">
                {!isActive && (
                  <p className="rounded-lg border border-gray-200 bg-gray-100 px-4 py-3 text-sm text-gray-700">
                    Inzerát je ve stavu „{statusText}“ — nelze ho už upravovat.
                  </p>
                )}
                {isActive && item.reserved && (
                  <p className="rounded-lg border border-blue-200 bg-blue-50 px-4 py-3 text-sm text-navydeep">
                    Rezervováno pro <strong>{item.reservedBuyerName || "kupce"}</strong>. Rezervaci
                    můžete změnit nebo dokončit v sekci{" "}
                    <Link to="/obchody" className="underline font-semibold">Moje obchody</Link>.
                  </p>
                )}
                {isActive && (
                  <Link
                    to={`/inzerat/${item.id}/upravit`}
                    className="w-full text-center bg-navy hover:bg-navydeep text-white rounded-lg py-2.5 font-semibold"
                  >
                    Upravit inzerát
                  </Link>
                )}
                <Link
                  to={`/prodat?copy=${item.id}`}
                  className="w-full text-center border border-navy text-navy rounded-lg py-2.5 font-semibold hover:bg-navy hover:text-white"
                >
                  Duplikovat inzerát
                </Link>
                {isActive && (
                  <button
                    onClick={() => setConfirmDelete(true)}
                    className="w-full bg-brand hover:bg-branddark text-white rounded-lg py-2.5 font-semibold"
                  >
                    Smazat inzerát
                  </button>
                )}
              </div>
            )}

            <div className="text-lg text-gray-800 mb-2 flex items-center gap-2 flex-wrap">
              <Link to={`/profil/${item.sellerId}`} className="hover:text-navy">
                Prodejce: {item.sellerName || `#${item.sellerId}`}
              </Link>
              <SellerRating userId={item.sellerId} showCount />
              <SellerBadges userId={item.sellerId} />
            </div>
            {!isOwner && (
              <div className="mb-6">
                <WithdrawalBanner listingId={item.id} />
              </div>
            )}
          </div>
        </div>

        <div className="mt-10">
          <h2 className="text-xl font-bold text-navydeep mb-3">Poloha nabídky</h2>
          <ListingMap lat={item.lat} lon={item.lon} title={item.title} />
        </div>

        {lightbox && images.length > 0 && (
          <div
            ref={lightboxRef}
            className="fixed inset-0 z-[60] flex items-center justify-center bg-black/85 p-4"
            role="dialog"
            aria-modal="true"
            aria-label="Zvětšená fotka"
          >
            <button
              data-autofocus
              onClick={() => setLightbox(false)}
              aria-label="Zavřít"
              className="absolute top-4 right-4 w-10 h-10 rounded-full bg-white/20 hover:bg-brand text-white text-xl font-bold"
            >
              ✕
            </button>
            {images.length > 1 && (
              <button
                onClick={() => setActive((a) => (a - 1 + images.length) % images.length)}
                aria-label="Předchozí"
                className="absolute left-3 top-1/2 -translate-y-1/2 w-10 h-10 rounded-full bg-white/20 hover:bg-brand text-white text-xl font-bold"
              >
                ‹
              </button>
            )}
            <ListingImage
              listingId={item.id}
              image={images[active] ?? images[0]}
              alt={item.title}
              className="max-h-[85vh] max-w-[90vw] object-contain rounded"
            />
            {images.length > 1 && (
              <button
                onClick={() => setActive((a) => (a + 1) % images.length)}
                aria-label="Další"
                className="absolute right-3 top-1/2 -translate-y-1/2 w-10 h-10 rounded-full bg-white/20 hover:bg-brand text-white text-xl font-bold"
              >
                ›
              </button>
            )}
            <p className="absolute bottom-4 text-white/70 text-sm">
              {active + 1} / {images.length} · šipky / Esc
            </p>
          </div>
        )}

        <div className="mt-10 grid grid-cols-1 md:grid-cols-2 gap-8">
          <div>
            <h2 className="text-xl font-bold text-navydeep mb-3">Recenze prodejce</h2>
            <div className="flex flex-col gap-3">
              {reviews.map((r) => (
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

                  {/* Námitka proti hodnocení — prodejce může napadnout jen jednou otevřenou námitkou. */}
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
                            Námitku posoudí administrátor. Nemá vliv na vaše hodnocení pro ostatní
                            kupce, dokud ji nevyřeší.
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
                </div>
              ))}
              {!reviews.length && <p className="text-sm text-gray-500">Zatím žádné recenze.</p>}
            </div>
          </div>

          <div>
            {user && !isOwner && isActive && (
              <>
                <h2 className="text-xl font-bold text-navydeep mb-3">Nahlásit inzerát</h2>
                <div className="flex gap-2">
                  <input
                    value={reportReason}
                    onChange={(e) => setReportReason(e.target.value)}
                    placeholder="Důvod…"
                    aria-label="Důvod nahlášení"
                    className="flex-1 border border-gray-300 rounded px-3 py-2 text-sm"
                  />
                  <button
                    onClick={() => void report()}
                    className="bg-navy text-white rounded px-4 py-2 text-sm font-semibold"
                  >
                    Nahlásit
                  </button>
                </div>
              </>
            )}

            {user && !isOwner && (isActive || eligibleTx.length > 0) && (
              <div className={user && !isOwner && isActive ? "mt-6" : ""}>
                <h3 className="font-semibold mb-2">Napsat recenzi</h3>
                {eligibleTx.length > 0 ? (
                  <div className="flex flex-col gap-2">
                    <label className="text-sm">
                      Dokončený nákup
                      <select
                        value={chosenTx}
                        onChange={(e) => setChosenTx(e.target.value)}
                        className="ml-2 border border-gray-300 rounded px-2 py-2 text-sm"
                      >
                        {eligibleTx.map((t) => (
                          <option key={t.id} value={t.id}>
                            #{t.id} · {t.listingTitle || `inzerát #${t.listingId}`} ·{" "}
                            {fmtPrice(t.priceCzk)}
                          </option>
                        ))}
                      </select>
                    </label>
                    <div className="flex flex-wrap gap-2 items-center">
                      <select
                        value={reviewRating}
                        onChange={(e) => setReviewRating(Number(e.target.value))}
                        aria-label="Počet hvězd"
                        className="border border-gray-300 rounded px-2 py-2 text-sm"
                      >
                        {[5, 4, 3, 2, 1].map((n) => (
                          <option key={n} value={n}>
                            {n} ★
                          </option>
                        ))}
                      </select>
                      <input
                        value={reviewText}
                        onChange={(e) => setReviewText(e.target.value)}
                        placeholder="Text recenze…"
                        className="flex-1 border border-gray-300 rounded px-3 py-2 text-sm"
                      />
                      <button
                        onClick={() => void sendReview()}
                        className="bg-navy text-white rounded px-4 py-2 text-sm font-semibold"
                      >
                        Odeslat
                      </button>
                    </div>
                  </div>
                ) : (
                  <p className="text-sm text-gray-500">
                    Hodnotit můžete po dokončeném nákupu tohoto inzerátu (Koupit nyní → dokončit
                    transakci v sekci <Link to="/obchody" className="underline">Moje obchody</Link>).
                  </p>
                )}
              </div>
            )}
          </div>
        </div>
      </div>

      <ConfirmDialog
        open={confirmDelete}
        title="Opravdu smazat inzerát?"
        confirmLabel="Smazat inzerát"
        danger
        onConfirm={() => { setConfirmDelete(false); void remove(); }}
        onCancel={() => setConfirmDelete(false)}
      />
    </div>
  );
}