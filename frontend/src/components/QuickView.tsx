import { useEffect, useRef, useState, type ReactElement } from "react";
import { useFocusTrap } from "./useFocusTrap";
import { Link } from "react-router-dom";
import { fmtPrice } from "../api";
import { useAuth } from "../auth";
import type { Listing } from "../types";
import { useFav } from "./favs";
import ListingImage from "./ListingImage";
import { SellerRating } from "./widgets";
import { listingStatusLabel } from "./options";
import { FavoriteStar } from "./FavoriteButton";

interface QuickViewProps {
  item: Listing;
  onClose: () => void;
  onBuy: (item: Listing) => void;
}

/** Rychlý náhled inzerátu bez odchodu z feedu: galerie se šipkami, cena, akce. */
export default function QuickView({
  item, onClose, onBuy,
}: QuickViewProps): ReactElement {
  const { user } = useAuth();
  const [fav, flip] = useFav(item.id);
  const images = item.images ?? [];
  const [active, setActive] = useState(0);
  const dialogRef = useRef<HTMLDivElement>(null);
  useFocusTrap(true, dialogRef);
  const isOwner = !!user && user.id === item.sellerId;
  const isActive = item.status === "active";
  const canBuy = isActive && !isOwner;
  const current = images[active] ?? images[0];

  useEffect(() => {
    setActive(0);
  }, [item.id]);

  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
      if (e.key === "ArrowRight" && images.length > 1) {
        setActive((a) => (a + 1) % images.length);
      }
      if (e.key === "ArrowLeft" && images.length > 1) {
        setActive((a) => (a - 1 + images.length) % images.length);
      }
    };
    document.addEventListener("keydown", onKey);
    document.body.style.overflow = "hidden";
    return () => {
      document.removeEventListener("keydown", onKey);
      document.body.style.overflow = "";
    };
  }, [onClose, images.length]);

  return (
    <div
      ref={dialogRef}
      className="fixed inset-0 z-[60] flex items-center justify-center p-4"
      role="dialog"
      aria-modal="true"
      aria-label={`Rychlý náhled ${item.title}`}
    >
      <div className="absolute inset-0 bg-black/50" onClick={onClose} />
      <div className="relative bg-white rounded-xl shadow-xl max-w-lg w-full max-h-[90vh] overflow-y-auto p-5">
        <button
          data-autofocus
          onClick={onClose}
          aria-label="Zavřít náhled"
          className="absolute top-3 right-3 z-20 w-8 h-8 rounded-full bg-black/50 hover:bg-brand text-white font-bold"
        >
          ✕
        </button>
        <div className="relative rounded-lg overflow-hidden bg-gray-100 aspect-[4/3] mb-3">
          {images.length ? (
            <ListingImage
              listingId={item.id}
              image={current}
              variant="medium"
              alt={item.title}
              className="w-full h-full object-cover"
            />
          ) : (
            <div className="w-full h-full flex items-center justify-center text-gray-400">Bez fotky</div>
          )}
          {images.length > 1 && (
            <>
              <button
                type="button"
                onClick={() => setActive((a) => (a - 1 + images.length) % images.length)}
                aria-label="Předchozí fotka"
                className="absolute left-2 top-1/2 -translate-y-1/2 w-9 h-9 rounded-full bg-white/90 hover:bg-white text-navydeep text-2xl leading-none font-bold shadow flex items-center justify-center"
              >
                ‹
              </button>
              <button
                type="button"
                onClick={() => setActive((a) => (a + 1) % images.length)}
                aria-label="Další fotka"
                className="absolute right-2 top-1/2 -translate-y-1/2 w-9 h-9 rounded-full bg-white/90 hover:bg-white text-navydeep text-2xl leading-none font-bold shadow flex items-center justify-center"
              >
                ›
              </button>
              <span className="absolute bottom-2 right-2 rounded bg-black/60 text-white text-xs px-2 py-0.5">
                {active + 1} / {images.length}
              </span>
            </>
          )}
          {isActive && item.reserved && (
            <span className="absolute bottom-2 left-2 rounded bg-navydeep/90 text-white text-xs font-semibold px-2 py-0.5">
              {item.reservedForMe ? "Rezervováno pro vás" : "Rezervováno"}
            </span>
          )}
        </div>
        <h3 className="text-xl font-bold leading-snug pr-8 [overflow-wrap:anywhere]">{item.title}</h3>
        <p className="text-2xl font-bold text-navydeep mt-1">{fmtPrice(item.priceCzk)}</p>
        <p className="text-[13px] text-gray-600 mt-1 flex flex-wrap items-center gap-x-1.5 gap-y-0.5">
          <span className="min-w-0 [overflow-wrap:anywhere]">
            Stav: {item.condition} · {item.city} · Prodejce: {item.sellerName || `#${item.sellerId}`}
          </span>
          <SellerRating userId={item.sellerId} />
        </p>
        <p className="text-sm text-gray-700 mt-2 line-clamp-4 [overflow-wrap:anywhere]">{item.description}</p>
        <div className="flex flex-col gap-2 mt-4">
          {canBuy ? (
            <>
              <div className="flex gap-2 items-stretch">
                <button
                  onClick={() => onBuy(item)}
                  className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-10 px-2 bg-brand hover:bg-branddark text-white rounded font-semibold text-sm"
                >
                  {item.reservedForMe ? "Rezervováno pro vás" : "Koupit nyní"}
                </button>
                <FavoriteStar active={fav} onToggle={() => void flip()} className="rounded-lg shadow-sm" />
                <Link
                  to={`/inzerat/${item.id}`}
                  className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-10 px-2 border border-navy text-navy rounded font-semibold text-sm hover:bg-navy hover:text-white"
                >
                  Otevřít detail →
                </Link>
              </div>
            </>
          ) : (
            <>
              {!isActive && (
                <p className="rounded border border-gray-200 bg-gray-100 px-3 py-2 text-sm text-gray-600">
                  Inzerát už není aktivní ({listingStatusLabel(item.status)}).
                </p>
              )}
              <div className="flex gap-2 items-stretch">
                {isOwner && isActive && (
                  <Link
                    to={`/inzerat/${item.id}/upravit`}
                    className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-10 px-2 bg-navy hover:bg-navydeep text-white rounded font-semibold text-sm"
                  >
                    Upravit inzerát
                  </Link>
                )}
                <FavoriteStar active={fav} onToggle={() => void flip()} className="rounded-lg shadow-sm" />
                <Link
                  to={`/inzerat/${item.id}`}
                  className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-10 px-2 border border-gray-300 rounded font-semibold text-sm hover:bg-gray-100"
                >
                  Otevřít detail →
                </Link>
              </div>
            </>
          )}
        </div>
      </div>
    </div>
  );
}
