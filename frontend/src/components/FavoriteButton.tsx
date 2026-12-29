import type { ReactElement } from "react";

/** Hvězdička oblíbených — plná zlatá = v oblíbených, obrys = přidat. */
export function FavoriteStar({
  active,
  onToggle,
  className = "",
  size = 18,
}: {
  active: boolean;
  onToggle: () => void;
  className?: string;
  size?: number;
}): ReactElement {
  const label = active ? "Odebrat z oblíbených" : "Přidat do oblíbených";
  return (
    <button
      type="button"
      onClick={(e) => {
        e.preventDefault();
        e.stopPropagation();
        onToggle();
      }}
      aria-pressed={active}
      aria-label={label}
      title={label}
      className={`inline-flex items-center justify-center w-9 h-9 rounded-full border transition-colors ${
        active
          ? "border-amber-300 bg-amber-50 text-amber-500 hover:bg-amber-100"
          : "border-gray-300 bg-white/95 text-gray-500 hover:text-amber-500 hover:border-amber-300"
      } ${className}`}
    >
      <svg width={size} height={size} viewBox="0 0 24 24" fill={active ? "currentColor" : "none"}
        stroke="currentColor" strokeWidth="1.8" strokeLinecap="round" strokeLinejoin="round" aria-hidden="true">
        <polygon points="12 2.5 15.09 8.76 22 9.77 17 14.64 18.18 21.52 12 18.27 5.82 21.52 7 14.64 2 9.77 8.91 8.76 12 2.5" />
      </svg>
    </button>
  );
}
