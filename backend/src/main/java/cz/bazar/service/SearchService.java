package cz.bazar.service;

import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import cz.bazar.dto.CommonDtos.Page;
import cz.bazar.dto.ListingDtos.ListingImageDto;
import cz.bazar.dto.ListingDtos.ListingResponse;
import cz.bazar.exception.ApiException;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.*;

import cz.bazar.domain.User;
import cz.bazar.domain.Reservation;
import cz.bazar.repository.ImageMeta;
import cz.bazar.repository.ListingImageRepository;
import cz.bazar.repository.ReservationRepository;
import cz.bazar.repository.UserRepository;
import org.springframework.beans.factory.annotation.Autowired;

@Service
@Slf4j
public class SearchService {
  private static final Set<String> SORT_ALLOW = Set.of("relevance", "newest", "priceAsc", "priceDesc");

  @PersistenceContext
  private EntityManager em;

  @Autowired
  private UserRepository users;

  @Autowired
  private ListingImageRepository images;

  @Autowired
  private ReservationRepository reservations;

  @Autowired
  private CurrentUserService current;

  /** Rozparsovaný kurzor: klíč řazení poslední položky stránky + její id. */
  record ParsedCursor(BigDecimal priceKey, Double scoreKey, long id) {}

  /**
   * Stránkovací kurzor podle řazení: `newest` = holé id (zpětně kompatibilní),
   * `priceAsc|priceDesc` = "cena:id", `relevance` = "skóre:id".
   * Obsahuje vždy klíč řazení poslední vrácené položky, takže další strana
   * pokračuje přesně tam, kde předchozí skončila (keyset, ne offset/id-only).
   */
  static ParsedCursor parseCursor(String sort, String cursor) {
    if (cursor == null || cursor.isBlank()) return null;
    try {
      if ("newest".equals(sort)) {
        String idPart = cursor.contains(":")
            ? cursor.substring(cursor.lastIndexOf(':') + 1) : cursor;
        return new ParsedCursor(null, null, Long.parseLong(idPart.trim()));
      }
      int sep = cursor.lastIndexOf(':');
      if (sep <= 0) throw new NumberFormatException("bez klíče");
      String keyPart = cursor.substring(0, sep).trim();
      long id = Long.parseLong(cursor.substring(sep + 1).trim());
      if ("priceAsc".equals(sort) || "priceDesc".equals(sort)) {
        return new ParsedCursor(new BigDecimal(keyPart), null, id);
      }
      return new ParsedCursor(null, Double.parseDouble(keyPart), id);
    } catch (NumberFormatException e) {
      throw ApiException.badRequest("INVALID_CURSOR", "Neplatný kurzor stránkování.");
    }
  }

  /**
   * Vyhledavani dle navrhu (viz README.md, kapitoly Databaze a REST API): BM25 (paradedb.*) + earthdistance.
   * p_queries se vazou jako parametr, nikdy konkatenaci.
   */
  @SuppressWarnings("unchecked")
  public Page<ListingResponse> search(String q, String category, BigDecimal minPrice, BigDecimal maxPrice,
                                      Double lat, Double lon, Double radiusKm, String sort,
                                      String cursor, int limit) {
    if (q != null && q.length() > 200) throw ApiException.badRequest("QUERY_TOO_LONG", "Dotaz je delší než 200 znaků.");
    if (sort == null) sort = "relevance";
    if (!SORT_ALLOW.contains(sort)) throw ApiException.badRequest("INVALID_SORT", "Neplatné řazení.");
    limit = Math.min(Math.max(limit, 1), 50);
    if ((lat != null || lon != null || radiusKm != null)) {
      if (lat == null || lon == null || radiusKm == null)
        throw ApiException.badRequest("INVALID_GEO", "Pro filtr polohy zadejte lat, lon i radiusKm.");
      if (lat < -90 || lat > 90 || lon < -180 || lon > 180)
        throw ApiException.badRequest("INVALID_GEO", "Neplatné souřadnice.");
      if (radiusKm <= 0 || radiusKm > 2000)
        throw ApiException.badRequest("INVALID_RADIUS", "Poloměr musí být 0–2000 km.");
    }

    ParsedCursor parsed = parseCursor(sort, cursor);
    boolean hasQ = q != null && !q.isBlank();
    boolean relevanceHasQ = hasQ && ("relevance".equals(sort) || sort == null);
    String orderBy = switch (sort) {
      case "priceAsc" -> "l.price_czk asc, l.id desc";
      case "priceDesc" -> "l.price_czk desc, l.id desc";
      case "newest" -> "l.id desc";
      default -> "score desc, l.id desc";
    };
    // ParadeDB score() nelze filtrovat ve WHERE ani v subquery — u relevance
    // s dotazem proto stránkujeme v Javě nad seřazenými dávkami (níže).
    // Bez dotazu je skóre všude 0, takže stačí klíč id.
    String cursorCond = parsed == null || relevanceHasQ ? "" : switch (sort) {
      case "priceAsc" -> " and (l.price_czk > CAST(:curKey AS NUMERIC) or (l.price_czk = CAST(:curKey AS NUMERIC) and l.id < :curId)) ";
      case "priceDesc" -> " and (l.price_czk < CAST(:curKey AS NUMERIC) or (l.price_czk = CAST(:curKey AS NUMERIC) and l.id < :curId)) ";
      default -> " and l.id < :curId ";
    };

    // ParadeDB 0.25 neumí OR-short-circuit s prázdným parse → BM25 klauzule jen při neprázdném q.
    // BM25 hledá celá slova ("play" nenajde "playstation"), proto přidáváme ILIKE podřetězec
    // na titul/popis/kategorii/město — částečný dotaz tak vždy něco najde.
    // Score se bere přímo z paradedb.score() (přípustný tvar dotazu; pro ILIKE-only
    // shody vrací 0, takže přirozeně řadí až za BM25 shody).
    String scoreCol = hasQ
        ? "paradedb.score(l.id) as score"
        : "0.0 as score";
    String bm25Cond = hasQ
        ? " and (l.id @@@ paradedb.parse(CAST(:q AS TEXT), lenient => true)"
            + " or l.title ilike '%' || CAST(:like AS TEXT) || '%'"
            + " or l.description ilike '%' || CAST(:like AS TEXT) || '%'"
            + " or l.category ilike '%' || CAST(:like AS TEXT) || '%'"
            + " or l.city ilike '%' || CAST(:like AS TEXT) || '%')"
        : "";

    String sql = """
        select l.id, l.seller_id, l.title, l.description, l.price_czk, l.category,
               l.condition, l.city, l.lat, l.lon, l.seller_type_snapshot, l.status, l.created_at,
               """ + scoreCol + "\n" + """
        from listings l
        where l.status = 'active'""" + bm25Cond + """
          and (CAST(:cat AS TEXT) is null or l.category = CAST(:cat AS TEXT))
          and l.price_czk between CAST(:min AS NUMERIC) and CAST(:max AS NUMERIC)
          and (CAST(:lat AS DOUBLE PRECISION) is null or (l.lat is not null and l.lon is not null and earth_distance(
                ll_to_earth(l.lat, l.lon), ll_to_earth(CAST(:lat AS DOUBLE PRECISION), CAST(:lon AS DOUBLE PRECISION))) <= CAST(:radiusM AS DOUBLE PRECISION)))
        """ + cursorCond + " order by " + orderBy + " limit :limit"
        + (relevanceHasQ ? " offset :offset" : "");

    try {
      Query query = em.createNativeQuery(sql);
      if (hasQ) {
        query.setParameter("q", q);
        query.setParameter("like", q.replace("\\", "").replace("%", "").replace("_", ""));
      }
      query.setParameter("cat", (category == null || category.isBlank()) ? null : category);
      query.setParameter("min", minPrice == null ? BigDecimal.ZERO : minPrice);
      query.setParameter("max", maxPrice == null ? PriceRules.MAX_PRICE : maxPrice);
      query.setParameter("lat", lat);
      query.setParameter("lon", lon);
      query.setParameter("radiusM", radiusKm == null ? null : radiusKm * 1000.0);
      if (parsed != null && !relevanceHasQ) {
        // :curKey existuje v SQL jen pro cenova razeni
        if ("priceAsc".equals(sort) || "priceDesc".equals(sort)) {
          query.setParameter("curKey", parsed.priceKey());
        }
        query.setParameter("curId", parsed.id());
      }
      if (relevanceHasQ) {
        // ParadeDB neumí filtrovat podle score ve WHERE — procházíme seřazené
        // dávky a kurzor (skóre, id) aplikujeme v Javě, dokud není strana plná.
        List<Object[]> kept = new ArrayList<>();
        int chunk = 100;
        int offset = 0;
        while (true) {
          query.setParameter("limit", chunk);
          query.setParameter("offset", offset);
          List<Object[]> rows = query.getResultList();
          for (Object[] r : rows) {
            double score = r[13] == null ? 0.0 : ((Number) r[13]).doubleValue();
            long id = ((Number) r[0]).longValue();
            if (parsed == null || score < parsed.scoreKey()
                || (score == parsed.scoreKey() && id < parsed.id())) {
              kept.add(r);
            }
          }
          if (kept.size() > limit || rows.size() < chunk) break;
          offset += chunk;
        }
        return mapRows(kept, limit, sort);
      }
      query.setParameter("limit", limit + 1);
      List<Object[]> rows = query.getResultList();
      return mapRows(rows, limit, sort);
    } catch (ApiException e) {
      throw e;
    } catch (Exception e) {
      log.warn("Primarni fulltext dotaz selhal, pouzivam fallback ({})", e.toString());
      // Fallback kdyz pg_search/earthdistance neni dostupna: bezpecny ILIKE + stejna pravidla,
      // geo filtr haversine rovnou v SQL (ne až po LIMITu).
      return fallback(q, category, minPrice, maxPrice, lat, lon, radiusKm, sort, parsed, limit);
    }
  }

  @SuppressWarnings("unchecked")
  private Page<ListingResponse> fallback(String q, String category, BigDecimal minPrice, BigDecimal maxPrice,
                                         Double lat, Double lon, Double radiusKm, String sort,
                                         ParsedCursor parsed, int limit) {
    String orderBy = switch (sort) {
      case "priceAsc" -> "l.price_czk asc, l.id desc";
      case "priceDesc" -> "l.price_czk desc, l.id desc";
      default -> "l.id desc";
    };
    String cursorCond = parsed == null ? "" : switch (sort) {
      case "priceAsc" -> " and (l.price_czk > CAST(:curKey AS NUMERIC) or (l.price_czk = CAST(:curKey AS NUMERIC) and l.id < :curId)) ";
      case "priceDesc" -> " and (l.price_czk < CAST(:curKey AS NUMERIC) or (l.price_czk = CAST(:curKey AS NUMERIC) and l.id < :curId)) ";
      default -> " and l.id < :curId ";
    };
    String geoCond = lat == null ? "" : """
          and l.lat is not null and l.lon is not null
          and 6371.0 * 2 * asin(least(1.0, sqrt(
                pow(sin(radians((l.lat - CAST(:lat AS DOUBLE PRECISION)) / 2.0)), 2)
                + cos(radians(CAST(:lat AS DOUBLE PRECISION))) * cos(radians(l.lat))
                * pow(sin(radians((l.lon - CAST(:lon AS DOUBLE PRECISION)) / 2.0)), 2))))
              <= CAST(:radiusKm AS DOUBLE PRECISION)
        """;
    String sql = """
        select l.id, l.seller_id, l.title, l.description, l.price_czk, l.category,
               l.condition, l.city, l.lat, l.lon, l.seller_type_snapshot, l.status, l.created_at
        from listings l
        where l.status = 'active'
          and (CAST(:q AS TEXT) is null or CAST(:q AS TEXT) = '' or l.title ilike '%' || CAST(:q AS TEXT) || '%' or l.description ilike '%' || CAST(:q AS TEXT) || '%')
          and (CAST(:cat AS TEXT) is null or l.category = CAST(:cat AS TEXT))
          and l.price_czk between CAST(:min AS NUMERIC) and CAST(:max AS NUMERIC)
        """ + geoCond + cursorCond + " order by " + orderBy + " limit :limit";
    Query query = em.createNativeQuery(sql);
    query.setParameter("q", q == null ? "" : q.replace("%", "").replace("_", ""));
    query.setParameter("cat", (category == null || category.isBlank()) ? null : category);
    query.setParameter("min", minPrice == null ? BigDecimal.ZERO : minPrice);
    query.setParameter("max", maxPrice == null ? PriceRules.MAX_PRICE : maxPrice);
    if (lat != null) {
      query.setParameter("lat", lat);
      query.setParameter("lon", lon);
      query.setParameter("radiusKm", radiusKm);
    }
    if (parsed != null) {
      // :curKey existuje ve fallback SQL jen pro cenova razeni
      if ("priceAsc".equals(sort) || "priceDesc".equals(sort)) {
        query.setParameter("curKey", parsed.priceKey());
      }
      query.setParameter("curId", parsed.id());
    }
    query.setParameter("limit", limit + 1);
    List<Object[]> rows = query.getResultList();
    // fallback řádky nemají score sloupec -> doplníme 0 (kurzor relevance pak jede přes id)
    List<Object[]> withScore = new ArrayList<>();
    for (Object[] r : rows) {
      Object[] copy = Arrays.copyOf(r, r.length + 1);
      copy[r.length] = 0.0;
      withScore.add(copy);
    }
    return mapRows(withScore, limit, sort);
  }

  private Page<ListingResponse> mapRows(List<Object[]> rows, int limit, String sort) {
    String next = null;
    List<Object[]> page = rows;
    if (rows.size() > limit) {
      page = rows.subList(0, limit);
      Object[] last = page.get(page.size() - 1);
      long lastId = ((Number) last[0]).longValue();
      next = switch (sort) {
        case "priceAsc", "priceDesc" -> PriceRules.format(decimal(last[4])) + ":" + lastId;
        case "newest" -> String.valueOf(lastId);
        default -> Double.toString(((Number) last[13]).doubleValue()) + ":" + lastId;
      };
    }
    List<ListingResponse> data = new ArrayList<>();
    Map<Long, String> names = sellerNames(page);
    Map<Long, List<ListingImageDto>> imagesForId = imagesFor(page);
    List<Long> listingIds = page.stream().map(r -> ((Number) r[0]).longValue()).distinct().toList();
    Map<Long, Long> reservedByListing = new HashMap<>();
    if (!listingIds.isEmpty()) {
      for (Reservation r : reservations.findByListingIdInAndStatus(listingIds, Reservation.CONFIRMED)) {
        reservedByListing.putIfAbsent(r.getListingId(), r.getBuyerId());
      }
    }
    Map<Long, String> reservedBuyerNames = new HashMap<>();
    if (!reservedByListing.isEmpty()) {
      for (User u : users.findAllById(new HashSet<>(reservedByListing.values()))) {
        reservedBuyerNames.put(u.getId(), u.getDisplayName());
      }
    }
    Long viewerId = current != null ? current.optionalId() : null;
    for (Object[] r : page) {
      long listingId = ((Number) r[0]).longValue();
      long sellerId = ((Number) r[1]).longValue();
      // Pozn: pri nativnim selectu s paradedb.score je poradi: ..., city, lat, lon, snapshot...
      // fallback i primarni dotaz maji stejne poradi do snapshotu.
      // (Na rozdíl od ListingService se souřadnice nezakrouhlovají — chování jako dřív.)
      Double lat = r[8] == null ? null : ((Number) r[8]).doubleValue();
      Double lon = r[9] == null ? null : ((Number) r[9]).doubleValue();
      Long reservedBuyerId = reservedByListing.get(listingId);
      boolean reserved = reservedBuyerId != null;
      boolean viewerIsSeller = viewerId != null && viewerId == sellerId;
      boolean viewerIsBuyer = viewerId != null && viewerId.equals(reservedBuyerId);
      // reservedBuyerId/Name vidí jen vlastník a dotčený kupující; jinak null (NON_NULL je vynechá).
      Long outReservedBuyerId = reserved && (viewerIsSeller || viewerIsBuyer) ? reservedBuyerId : null;
      String outReservedBuyerName = reserved && viewerIsSeller
          ? reservedBuyerNames.get(reservedBuyerId) : null;
      data.add(new ListingResponse(
          listingId, sellerId, names.get(sellerId),
          (String) r[2], (String) r[3], decimal(r[4]).setScale(PriceRules.SCALE),
          (String) r[5], (String) r[6], (String) r[7], lat, lon,
          (String) r[10], (String) r[11], createdAt(r[12]),
          imagesForId.getOrDefault(listingId, List.of()),
          reserved, reserved && viewerIsBuyer, outReservedBuyerId, outReservedBuyerName,
          null, null));
    }
    return new Page<>(data, next);
  }

  private static BigDecimal decimal(Object value) {
    if (value == null) return null;
    return value instanceof BigDecimal b ? b : new BigDecimal(value.toString());
  }

  /** Native dotaz vrací created_at jako java.sql.Timestamp — sjednotit na OffsetDateTime. */
  private static OffsetDateTime createdAt(Object value) {
    if (value == null) return null;
    if (value instanceof OffsetDateTime odt) return odt;
    if (value instanceof java.sql.Timestamp ts) return ts.toInstant().atOffset(ZoneOffset.UTC);
    if (value instanceof java.time.Instant inst) return inst.atOffset(ZoneOffset.UTC);
    throw new IllegalStateException("Neočekávaný typ created_at: " + value.getClass());
  }

  private Map<Long, String> sellerNames(List<Object[]> rows) {
    Set<Long> ids = new HashSet<>();
    for (Object[] r : rows) ids.add(((Number) r[1]).longValue());
    Map<Long, String> out = new HashMap<>();
    if (!ids.isEmpty()) {
      for (User u : users.findAllById(ids)) out.put(u.getId(), u.getDisplayName());
    }
    return out;
  }

  private Map<Long, List<ListingImageDto>> imagesFor(List<Object[]> rows) {
    Set<Long> ids = new HashSet<>();
    for (Object[] r : rows) ids.add(((Number) r[0]).longValue());
    Map<Long, List<ListingImageDto>> out = new HashMap<>();
    if (ids.isEmpty()) return out;
    // Jeden dávkový dotaz místo N+1 podle inzerátů stránky — jen metadata,
    // bez binárních sloupců (fotka se stahuje až přes endpoint s variantou).
    for (ImageMeta img : images.findMetaByListingIdIn(ids)) {
      out.computeIfAbsent(img.getListingId(), k -> new ArrayList<>())
          .add(ListingService.imageMeta(img));
    }
    return out;
  }
}
