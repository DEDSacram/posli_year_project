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
  const statusText = listingStatusLabel(item.status || "active");

  return (
    <div className="flex flex-col gap-3 h-full min-w-0">
      <div className="flex gap-3 sm:gap-4">
        <div className="w-[34%] sm:w-[40%] shrink-0 flex flex-col gap-1.5">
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
              className="absolute top-1.5 right-1.5 z-10 shadow-sm w-8 h-8"
              size={16}
            />
            {isActive && item.reserved && (
              <span className="absolute bottom-1.5 left-1.5 z-10 rounded bg-navydeep/90 text-white text-[10px] font-semibold px-1.5 py-0.5 shadow">
                {item.reservedForMe ? "Rezervováno pro vás" : "Rezervováno"}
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
                    <span className="absolute inset-0 bg-black/45 text-white text-xs font-bold flex items-center justify-center">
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
            <h3 className="text-[17px] font-bold leading-snug hover:text-navy line-clamp-2 [overflow-wrap:anywhere]">
              {item.title}
            </h3>
          </Link>
          <p className="mt-1 text-[12px] leading-relaxed text-gray-600 line-clamp-2 [overflow-wrap:anywhere]">
            {item.description}
          </p>
          <div className="mt-2 flex flex-wrap gap-x-3 gap-y-0.5 text-[12px] text-gray-600">
            <span className="whitespace-nowrap">Stav: <span className="text-gray-800">{item.condition}</span></span>
            <span className="whitespace-nowrap">Kategorie: <span className="text-gray-800">{catLabel(item.category)}</span></span>
            <span className="whitespace-nowrap">Lokalita: <span className="text-gray-800">{item.city}</span></span>
          </div>
          <p className="text-[22px] font-bold mt-2">{fmtPrice(item.priceCzk)}</p>
          <div className="mt-auto pt-3 flex gap-1.5 items-stretch">
            {canBuy ? (
              <button
                onClick={() => onBuy?.(item)}
                className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-9 px-2 bg-brand hover:bg-branddark text-white rounded font-semibold text-sm transition-colors shadow-sm"
              >
                {item.reservedForMe ? "Rezervováno pro vás" : "Koupit nyní"}
              </button>
            ) : isOwner && isActive ? (
              <Link
                to={`/inzerat/${item.id}/upravit`}
                className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-9 px-2 bg-navy hover:bg-navydeep text-white rounded font-semibold text-sm transition-colors shadow-sm"
              >
                Upravit inzerát
              </Link>
            ) : (
              <span className="flex-1 min-w-0 inline-flex items-center justify-center text-center min-h-9 px-2 bg-gray-100 border border-gray-300 text-gray-600 rounded font-semibold text-sm">
                {statusText}
              </span>
            )}
            {onQuick && (
              <button
                onClick={() => onQuick(item)}
                title="Rychlý náhled"
                aria-label={`Rychlý náhled ${item.title}`}
                className="shrink-0 inline-flex items-center justify-center px-2.5 sm:px-3 min-h-9 bg-white border border-gray-300 hover:border-navy hover:text-navy rounded text-sm font-semibold transition-colors shadow-sm"
              >
                👁
              </button>
            )}
          </div>
        </div>
      </div>
      <div className="flex items-center gap-1.5 text-[13px] font-medium text-gray-800 mt-auto">
        <span className="min-w-0 [overflow-wrap:anywhere]">
          Prodejce: {item.sellerName || `#${item.sellerId}`}
        </span>
        <SellerRating userId={item.sellerId} />
      </div>
    </div>
  );
}
