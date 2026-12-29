import { Link } from "react-router-dom";
import { fmtPrice } from "../api";
import { useAuth } from "../auth";
import type { Listing } from "../types";
import { useFav } from "./favs";
import ListingImage from "./ListingImage";
import { SellerRating } from "./widgets";
import { catLabel, listingStatusLabel } from "./options";
import { FavoriteStar } from "./FavoriteButton";

/** Náhradník obrázku, dokud se fotka načítá nebo když inzerát žádnou nemá. */
export function Placeholder({ className = "" }: { className?: string }): React.ReactElement {
  return (
    <div
      className={`w-full h-full bg-gray-200 flex items-center justify-center text-gray-400 ${className}`}
    >
      <svg width="40" height="40" viewBox="0 0 24 24" fill="none" stroke="currentColor" strokeWidth="1.5">
        <rect x="3" y="3" width="18" height="18" rx="2" />
        <circle cx="8.5" cy="8.5" r="1.5" />
        <polyline points="21 15 16 10 5 21" />
      </svg>
    </div>
  );
}

interface ListingCardProps {
  item: Listing;
  onBuy?: (item: Listing) => void;
  onQuick?: (item: Listing) => void;
}

/**
 * Karta inzerátu: vlevo hlavní fotka a přímo pod ní další fotky (bez duplicity
 * hlavní), vpravo informace, cena a akce. Hvězdička v rohu ukládá do oblíbených.
 */
export default function ListingCard({
  item, onBuy, onQuick,
}: ListingCardProps): React.ReactElement {
  const { user } = useAuth();
  const [fav, flip] = useFav(item.id);
  const images = item.images ?? [];
  // Hlavní fotka je images[0]; pod ní jen další fotky (žádná duplicita).
  const extraThumbs = images.slice(1, 4);
  const remaining = Math.max(0, images.length - 4);
  const isOwner = !!user && user.id === item.sellerId;
  const isActive = item.status === "active";
  // Kupní akce dávají smysl jen kupci u aktivního inzerátu.
  const canBuy = isActive && !isOwner;
  const reservedForOther = isActive && !!item.reserved && !item.reservedForMe && !isOwner;
  const statusText = listingStatusLabel(item.status || "active");

  return (
    <div className="flex gap-3 min-w-0">
      <div className="w-[33%] sm:w-[36%] shrink-0 flex flex-col gap-1">
        <div className="relative">
          <Link
            to={`/inzerat/${item.id}`}
            className="relative block w-full aspect-[3/4] sm:aspect-[4/3] bg-gray-200 rounded-lg overflow-hidden border border-gray-200"
          >
            {images.length ? (
              <ListingImage
                listingId={item.id}
                image={images[0]}
                variant="thumb"
                alt={item.title}
                className="absolute inset-0 w-full h-full object-cover"
                loading="lazy"
              />
            ) : (
              <Placeholder className="absolute inset-0" />
            )}
          </Link>
          <FavoriteStar
            active={fav}
            onToggle={() => void flip()}
            className="absolute top-1 right-1 z-10 shadow-sm w-7 h-7"
            size={14}
          />
          {isActive && item.reserved && (
            <span className="absolute bottom-1 left-1 z-10 max-w-[calc(100%-8px)] truncate rounded bg-navydeep/95 text-white text-[10px] font-semibold px-1.5 py-0.5 shadow">
              🔒 {item.reservedForMe
                ? "Rezervováno pro vás"
                : isOwner && item.reservedBuyerName
                  ? `Rezervováno pro ${item.reservedBuyerName}`
                  : "Rezervováno"}
            </span>
          )}
        </div>
        {extraThumbs.length > 0 && (
          <div className="grid grid-cols-3 gap-1">
            {extraThumbs.map((t, idx) => (
              <Link
                key={t.id}
                to={`/inzerat/${item.id}`}
                className="relative w-full min-w-0 aspect-square bg-gray-200 rounded overflow-hidden border border-gray-300 block"
              >
                <ListingImage
                  listingId={item.id}
                  image={t}
                  variant="thumb"
                  alt=""
                  className="w-full h-full object-cover"
                  loading="lazy"
                />
                {idx === 2 && remaining > 0 && (
                  <span className="absolute inset-0 bg-black/45 text-white text-[10px] font-bold flex items-center justify-center">
                    +{remaining}
                  </span>
                )}
              </Link>
            ))}
          </div>
        )}
      </div>
      <div className="flex-1 min-w-0 flex flex-col">
        <Link to={`/inzerat/${item.id}`}>
          <h3 className="text-[15px] font-bold leading-tight hover:text-navy line-clamp-2 [overflow-wrap:anywhere]">
            {item.title}
          </h3>
        </Link>
        <p className="mt-0.5 text-[11px] leading-tight text-gray-600 flex flex-wrap items-center gap-x-1 gap-y-0.5">
          <span className="min-w-0 [overflow-wrap:anywhere]">
            Prodejce: <span className="text-gray-800 font-medium">{item.sellerName || `#${item.sellerId}`}</span>
          </span>
          <SellerRating userId={item.sellerId} showCount />
        </p>
        <p className="mt-1 text-[11px] leading-snug text-gray-600 line-clamp-2 [overflow-wrap:anywhere]">
          {item.description}
        </p>
        <p className="mt-1 text-[11px] leading-tight text-gray-600">
          Stav: <span className="text-gray-800">{item.condition}</span>
          {" · "}Kategorie: <span className="text-gray-800">{catLabel(item.category)}</span>
        </p>
        <p className="text-[11px] leading-tight text-gray-600">
          Lokalita: <span className="text-gray-800 font-medium">{item.city}</span>
        </p>
        <p className="text-[19px] font-bold mt-1.5 leading-none">{fmtPrice(item.priceCzk)}</p>
        <div className="mt-2 flex gap-1.5 items-stretch">
          {canBuy ? (
            reservedForOther ? (
              <button
                disabled
                className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-8 px-2 bg-gray-100 border border-gray-300 text-gray-600 rounded font-semibold text-xs cursor-not-allowed"
              >
                Rezervováno
              </button>
            ) : (
              <button
                onClick={() => onBuy?.(item)}
                className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-8 px-2 bg-brand hover:bg-branddark text-white rounded font-semibold text-xs transition-colors shadow-sm"
              >
                {item.reservedForMe ? "Rezervováno pro vás" : "Koupit nyní"}
              </button>
            )
          ) : isOwner && isActive ? (
            <Link
              to={`/inzerat/${item.id}/upravit`}
              className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-8 px-2 bg-navy hover:bg-navydeep text-white rounded font-semibold text-xs transition-colors shadow-sm"
            >
              Upravit inzerát
            </Link>
          ) : (
            <span className="flex-1 min-w-0 inline-flex items-center justify-center text-center min-h-8 px-2 bg-gray-100 border border-gray-300 text-gray-600 rounded font-semibold text-xs">
              {statusText}
            </span>
          )}
          {onQuick && (
            <button
              onClick={() => onQuick(item)}
              title="Rychlý náhled"
              aria-label={`Rychlý náhled ${item.title}`}
              className="shrink-0 inline-flex items-center justify-center px-2 min-h-8 bg-white border border-gray-300 hover:border-navy hover:text-navy rounded text-xs font-semibold transition-colors shadow-sm"
            >
              👁
            </button>
          )}
        </div>
      </div>
    </div>
  );
}
