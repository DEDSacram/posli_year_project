import { useEffect, useRef, type ReactElement } from "react";
import { useFocusTrap } from "./useFocusTrap";
import { Link } from "react-router-dom";
import { fmtPrice } from "../api";
import { useAuth } from "../auth";
import type { Listing } from "../types";
import { useFav } from "./favs";
import ListingImage from "./ListingImage";
import { SellerRating } from "./widgets";
import { listingStatusLabel } from "./options";

interface QuickViewProps {
  item: Listing;
  onClose: () => void;
  onBuy: (item: Listing) => void;
  onContact: (item: Listing) => void;
}

/** Rychlý náhled inzerátu bez odchodu z feedu: fotka, cena, prodejce, akce. */
export default function QuickView({
  item, onClose, onBuy, onContact,
}: QuickViewProps): ReactElement {
  const { user } = useAuth();
  const [fav, flip] = useFav(item.id);
  const images = item.images ?? [];
  const dialogRef = useRef<HTMLDivElement>(null);
  useFocusTrap(true, dialogRef);
  const isOwner = !!user && user.id === item.sellerId;
  const isActive = item.status === "active";
  const canBuy = isActive && !isOwner;

  useEffect(() => {
    const close = (e: KeyboardEvent) => {
      if (e.key === "Escape") onClose();
    };
    document.addEventListener("keydown", close);
    document.body.style.overflow = "hidden";
    return () => {
      document.removeEventListener("keydown", close);
      document.body.style.overflow = "";
    };
  }, [onClose]);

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
          className="absolute top-3 right-3 w-8 h-8 rounded-full bg-black/50 hover:bg-brand text-white font-bold"
        >
          ✕
        </button>
        <div className="rounded-lg overflow-hidden bg-gray-100 aspect-[4/3] mb-3">
          {images.length ? (
            <ListingImage
              listingId={item.id}
              image={images[0]}
              variant="medium"
              alt={item.title}
              className="w-full h-full object-cover"
            />
          ) : (
            <div className="w-full h-full flex items-center justify-center text-gray-400">Bez fotky</div>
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
                  Koupit nyní
                </button>
                <button
                  onClick={() => void flip()}
                  className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-10 px-2 bg-btngray hover:bg-btngraydark text-gray-900 rounded font-medium text-sm"
                >
                  {fav ? "✓ V oblíbených" : "Přidat do oblíbených"}
                </button>
              </div>
              <div className="flex gap-2 items-stretch">
                <button
                  onClick={() => onContact(item)}
                  className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-10 px-2 border border-navy text-navy rounded font-semibold text-sm hover:bg-navy hover:text-white"
                >
                  💬 Mám zájem
                </button>
                <Link
                  to={`/inzerat/${item.id}`}
                  className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-10 px-2 border border-gray-300 rounded font-semibold text-sm hover:bg-gray-100"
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
                <button
                  onClick={() => void flip()}
                  className={`${isOwner && isActive ? "" : "flex-1"} min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-10 px-2 bg-btngray hover:bg-btngraydark text-gray-900 rounded font-medium text-sm`}
                >
                  {fav ? "✓ V oblíbených" : "Přidat do oblíbených"}
                </button>
              </div>
              <Link
                to={`/inzerat/${item.id}`}
                className="w-full inline-flex items-center justify-center text-center leading-tight min-h-10 px-2 border border-gray-300 rounded font-semibold text-sm hover:bg-gray-100"
              >
                Otevřít detail →
              </Link>
            </>
          )}
        </div>
      </div>
    </div>
  );
}