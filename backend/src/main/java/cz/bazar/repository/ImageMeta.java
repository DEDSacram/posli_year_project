package cz.bazar.repository;

/**
 * Lehká projekce obrázku pro seznamové dotazy (feed, vyhledávání) — výběr bez
 * binárních sloupců (data/thumb/medium), ať stránka inzerátů netáhí do paměti
 * bajty fotek, které v JSON končí jen jako odkazy.
 */
public interface ImageMeta {
  Long getListingId();

  Long getId();

  String getMime();

  Integer getSortOrder();

  Boolean getHasThumb();

  Boolean getHasMedium();

  Integer getWidth();

  Integer getHeight();
}
