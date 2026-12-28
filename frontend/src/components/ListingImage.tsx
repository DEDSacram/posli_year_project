import { useEffect, useState, type ImgHTMLAttributes, type ReactElement } from "react";
import { fetchListingImageUrl, type ImageVariant } from "../api";

/** Průhledný 1×1 px obrázek, dokud se fotka nestáhne (žádný "rozbitý" ikonový placeholder). */
const BLANK = "data:image/gif;base64,R0lGODlhAQABAIAAAAAAAP///ywAAAAAAQABAAACAUwAOw==";

type ListingImageProps = Omit<ImgHTMLAttributes<HTMLImageElement>, "src"> & {
  listingId: number;
  image: { id: number };
  /** Velikost z backendu: thumb pro karty/miniatury, medium pro větší náhledy; default full. */
  variant?: ImageVariant;
};

/**
 * <img> s autentizací. Prohlížeč k `<img src>` neposílá Authorization,
 * proto data načteme přes fetch se stejným tokenem jako ostatní API volání
 * a výsledek zobrazíme přes blob: URL (nutné pro dokončené inzeráty).
 */
export default function ListingImage({
  listingId, image, variant = "full", alt = "", className = "", ...rest
}: ListingImageProps): ReactElement {
  const [loaded, setLoaded] = useState<{ key: string; url: string } | null>(null);
  const [failed, setFailed] = useState(false);
  const imgId = image.id;
  const key = `${imgId}:${variant}`;
  const src = loaded?.key === key ? loaded.url : BLANK;

  useEffect(() => {
    let active = true;
    let objectUrl: string | null = null;
    setFailed(false);
    fetchListingImageUrl(listingId, { id: imgId }, variant)
      .then((url) => {
        objectUrl = url;
        if (active) setLoaded({ key, url });
        else URL.revokeObjectURL(url);
      })
      .catch(() => {
        if (active) setFailed(true);
      });
    return () => {
      active = false;
      if (objectUrl) URL.revokeObjectURL(objectUrl);
    };
  }, [listingId, imgId, variant, key]);

  if (failed) {
    return (
      <div
        role="img"
        aria-label={alt || "Fotka inzerátu"}
        className={`flex items-center justify-center bg-gray-100 text-gray-400 text-xs ${className}`}
      >
        Bez fotky
      </div>
    );
  }
  return <img {...rest} className={className} src={src} alt={alt} />;
}
