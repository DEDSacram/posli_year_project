package cz.bazar.service;

import cz.bazar.domain.Favorite;
import cz.bazar.domain.Listing;
import cz.bazar.domain.User;
import cz.bazar.dto.ListingDtos.ListingResponse;
import cz.bazar.dto.ListingDtos.RemovedListingResponse;
import cz.bazar.dto.UserDtos.FavoriteResponse;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.FavoriteRepository;
import cz.bazar.repository.ListingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashMap;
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

  /**
   * Plné inzeráty + pahýly {id, removed:true} pro smazané/odstraněné.
   * Heterogenní seznam → {@code List<Object>} (ListingResponse nebo RemovedListingResponse).
   */
  @Transactional(readOnly = true)
  public List<Object> mine() {
    User me = current.require();
    List<Favorite> favs = favorites.findByUserIdOrderByIdDesc(me.getId());
    Map<Long, Listing> byId = new HashMap<>();
    listings.findAllById(favs.stream().map(Favorite::getListingId).distinct().toList())
        .forEach(l -> byId.put(l.getId(), l));
    List<Listing> present = favs.stream().map(f -> byId.get(f.getListingId()))
        .filter(l -> l != null && !"removed".equals(l.getStatus()) && !"deleted".equals(l.getStatus()))
        .toList();
    Map<Long, ListingResponse> mapped = new HashMap<>();
    listingService.toResponses(present).forEach(r -> mapped.put(r.id(), r));
    List<Object> out = new ArrayList<>();
    for (Favorite f : favs) {
      Listing l = byId.get(f.getListingId());
      if (l == null || "removed".equals(l.getStatus()) || "deleted".equals(l.getStatus())) {
        out.add(new RemovedListingResponse(f.getListingId(), true));
      } else {
        ListingResponse r = mapped.get(f.getListingId());
        // Zlevnění od uložení (badge v Oblíbených).
        if (f.getPriceAtSave() != null && l.getPriceCzk().compareTo(f.getPriceAtSave()) < 0) {
          r = r.withPriceDrop(f.getPriceAtSave().setScale(PriceRules.SCALE),
              f.getPriceAtSave().subtract(l.getPriceCzk()).setScale(PriceRules.SCALE));
        }
        out.add(r);
      }
    }
    return out;
  }

  @Transactional
  public FavoriteResponse add(Long listingId) {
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
    return new FavoriteResponse(true, listingId);
  }

  @Transactional
  public FavoriteResponse remove(Long listingId) {
    User me = current.require();
    favorites.deleteByUserIdAndListingId(me.getId(), listingId);
    return new FavoriteResponse(false, listingId);
  }
}
