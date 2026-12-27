package cz.bazar.service;

import cz.bazar.domain.Favorite;
import cz.bazar.domain.Listing;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.FavoriteRepository;
import cz.bazar.repository.ListingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Oblíbené inzeráty navázané na uživatelský profil (ne na zařízení). */
@Service
@RequiredArgsConstructor
public class FavoriteService {
  private final FavoriteRepository favorites;
  private final ListingRepository listings;
  private final ListingService listingService;
  private final CurrentUserService current;
  private final IntegrityTxOps txOps;

  @Transactional(readOnly = true)
  public List<Long> ids() {
    User me = current.require();
    return favorites.findByUserIdOrderByIdDesc(me.getId()).stream()
        .map(Favorite::getListingId).toList();
  }

  /** Plné inzeráty + pahýly {id, removed:true} pro smazané/odstraněné. */
  @Transactional(readOnly = true)
  public List<Map<String, Object>> mine() {
    User me = current.require();
    List<Favorite> favs = favorites.findByUserIdOrderByIdDesc(me.getId());
    Map<Long, Listing> byId = new HashMap<>();
    listings.findAllById(favs.stream().map(Favorite::getListingId).distinct().toList())
        .forEach(l -> byId.put(l.getId(), l));
    List<Listing> present = favs.stream().map(f -> byId.get(f.getListingId()))
        .filter(l -> l != null && !"removed".equals(l.getStatus()) && !"deleted".equals(l.getStatus()))
        .toList();
    Map<Long, Map<String, Object>> mapped = new HashMap<>();
    listingService.toMaps(present).forEach(m -> mapped.put((Long) m.get("id"), m));
    List<Map<String, Object>> out = new ArrayList<>();
    for (Favorite f : favs) {
      Listing l = byId.get(f.getListingId());
      if (l == null || "removed".equals(l.getStatus()) || "deleted".equals(l.getStatus())) {
        Map<String, Object> stub = new LinkedHashMap<>();
        stub.put("id", f.getListingId());
        stub.put("removed", true);
        out.add(stub);
      } else {
        Map<String, Object> m = mapped.get(f.getListingId());
        // Zlevnění od uložení (badge v Oblíbených).
        if (f.getPriceAtSave() != null && l.getPriceCzk().compareTo(f.getPriceAtSave()) < 0) {
          m.put("savedPriceCzk", f.getPriceAtSave().setScale(PriceRules.SCALE));
          m.put("priceDrop", f.getPriceAtSave().subtract(l.getPriceCzk()).setScale(PriceRules.SCALE));
        }
        out.add(m);
      }
    }
    return out;
  }

  @Transactional
  public Map<String, Object> add(Long listingId) {
    User me = current.require();
    Listing l = listings.findById(listingId)
        .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if ("removed".equals(l.getStatus()))
      throw ApiException.notFound("LISTING_REMOVED", "Inzerát byl odstraněn moderací.");
    if ("deleted".equals(l.getStatus()))
      throw ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen.");
    if (!favorites.existsByUserIdAndListingId(me.getId(), listingId)) {
      Favorite f = new Favorite();
      f.setUserId(me.getId());
      f.setListingId(listingId);
      f.setCreatedAt(OffsetDateTime.now());
      f.setPriceAtSave(l.getPriceCzk());
      try {
        txOps.insertFavorite(f);
      } catch (org.springframework.dao.DataIntegrityViolationException race) {
        // Souběžné uložení téhož srdíčka vyhrálo závod — výsledek je stejný (idempotentní).
      }
    } else {
      // Starší srdíčko bez uložené ceny — doplnit pro badge zlevnění.
      favorites.findByUserIdAndListingId(me.getId(), listingId).ifPresent(f -> {
        if (f.getPriceAtSave() == null) {
          f.setPriceAtSave(l.getPriceCzk());
          favorites.save(f);
        }
      });
    }
    return Map.of("favorited", true, "listingId", listingId);
  }

  @Transactional
  public Map<String, Object> remove(Long listingId) {
    User me = current.require();
    favorites.deleteByUserIdAndListingId(me.getId(), listingId);
    return Map.of("favorited", false, "listingId", listingId);
  }
}
