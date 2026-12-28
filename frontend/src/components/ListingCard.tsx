import { Link } from "react-router-dom";
import { fmtPrice } from "../api";
import { useAuth } from "../auth";
import type { Listing } from "../types";
import { useFav } from "./favs";
import ListingImage from "./ListingImage";
import { SellerRating } from "./widgets";
import { catLabel, listingStatusLabel } from "./options";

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
  onContact?: (item: Listing) => void;
  onQuick?: (item: Listing) => void;
}

/**
 * Karta inzerátu dle `design/bazar_marketplace.html`:
 * horní řádek (fotka / údaje + cena + tlačítka), dolní řádek
 * (náhledy / prodejce + popis). Karta má plnou výšku řádku mřížky a dolní
 * blok se drží u spodní hrany, aby karty v řádku lícovaly.
 */
export default function ListingCard({
  item, onBuy, onContact, onQuick,
}: ListingCardProps): React.ReactElement {
  const { user } = useAuth();
  const [fav, flip] = useFav(item.id);
  const images = item.images ?? [];
  const thumbs = images.slice(0, 3);
  const isOwner = !!user && user.id === item.sellerId;
  const isActive = item.status === "active";
  // Kupní/prodejní akce dávají smysl jen kupci u aktivního inzerátu.
  const canBuy = isActive && !isOwner;
  const statusText = listingStatusLabel(item.status || "active");

  return (
    <div className="flex flex-col gap-3 h-full min-w-0">
      <div className="flex gap-3 sm:gap-4">
        <Link
          to={`/inzerat/${item.id}`}
          className="relative block w-[34%] sm:w-[40%] shrink-0 self-start aspect-[3/4] sm:aspect-[4/3] bg-gray-200 rounded-lg overflow-hidden border border-gray-200"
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
          <div className="mt-auto pt-3 flex flex-col gap-1.5">
            <div className="flex gap-1.5 items-stretch">
              {canBuy ? (
                <button
                  onClick={() => onBuy?.(item)}
                  className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-9 px-2 bg-brand hover:bg-branddark text-white rounded font-semibold text-sm transition-colors shadow-sm"
                >
                  Koupit nyní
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
                  className="shrink-0 inline-flex items-center justify-center px-2.5 sm:px-3 bg-white border border-gray-300 hover:border-navy hover:text-navy rounded text-sm font-semibold transition-colors shadow-sm"
                >
                  👁
                </button>
              )}
            </div>
            <div className="flex gap-1.5 items-stretch">
              <button
                onClick={() => void flip()}
                className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-9 px-2 bg-btngray hover:bg-btngraydark text-gray-900 rounded font-medium text-sm transition-colors shadow-sm"
              >
                {fav ? "✓ V oblíbených" : "Přidat do oblíbených"}
              </button>
              {canBuy && onContact && (
                <button
                  onClick={() => onContact(item)}
                  title="Rychlá reakce — napsat prodejci"
                  className="flex-1 min-w-0 inline-flex items-center justify-center text-center leading-tight min-h-9 px-2 border border-navy text-navy hover:bg-navy hover:text-white rounded font-semibold text-sm transition-colors shadow-sm"
                >
                  💬 Mám zájem
                </button>
              )}
            </div>
          </div>
        </div>
      </div>
      <div className="flex gap-3 sm:gap-4 items-start mt-auto">
        {thumbs.length > 0 && (
          <div className="w-[34%] sm:w-[40%] flex gap-1 shrink-0">
            {thumbs.map((t) => (
              <Link
                key={t.id}
                to={`/inzerat/${item.id}`}
                className="w-1/3 min-w-0 aspect-square bg-gray-200 rounded overflow-hidden border border-gray-300 block"
              >
                <ListingImage
                  listingId={item.id}
                  image={t}
                  variant="thumb"
                  alt=""
                  className="w-full h-full object-cover"
                  loading="lazy"
                />
              </Link>
            ))}
          </div>
        )}
        <div className="flex-1 min-w-0">
          <p className="text-[13px] font-medium text-gray-800 flex flex-wrap items-center gap-x-1.5 gap-y-0.5">
            <span className="min-w-0 [overflow-wrap:anywhere]">
              Prodejce: {item.sellerName || `#${item.sellerId}`}
            </span>
            <SellerRating userId={item.sellerId} />
          </p>
        </div>
      </div>
    </div>
  );
}
