package cz.bazar.service;

import cz.bazar.domain.Listing;
import cz.bazar.domain.ListingImage;
import cz.bazar.domain.Reservation;
import cz.bazar.domain.User;
import cz.bazar.dto.Dtos.*;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.ImageMeta;
import cz.bazar.repository.ListingImageRepository;
import cz.bazar.repository.ListingRepository;
import cz.bazar.repository.ReservationRepository;
import cz.bazar.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;
import cz.bazar.repository.SaleTransactionRepository;

import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;
import javax.imageio.ImageIO;

@Service
@RequiredArgsConstructor
public class ListingService {
  private static final Set<String> ALLOWED_MIME = Set.of("image/jpeg", "image/png", "image/webp");
  private final ListingRepository listings;
  private final ListingImageRepository images;
  private final SellerService sellers;
  private final CurrentUserService current;
  private final UserRepository users;
  private final NotificationService notificationService;
  private final SaleTransactionRepository transactions;
  private final ReservationRepository reservations;

  @Transactional
  public Listing create(ListingCreate r) {
    User me = current.require();
    BigDecimal price = PriceRules.normalize(r.priceCzk());
    sellers.requirePublishableForNewListing(me, price);
    Listing l = new Listing();
    l.setSellerId(me.getId());
    l.setTitle(r.title().strip());
    l.setDescription(r.description().strip());
    l.setPriceCzk(price);
    l.setCategory(r.category());
    l.setConditionValue(r.condition());
    l.setCity(r.city());
    // Poloha jen se souhlasem (explicitne predana lat/lon), nikdy z DAC7 adresy
    if (r.lat() != null || r.lon() != null) {
      if (r.lat() == null || r.lon() == null) throw ApiException.badRequest("INVALID_GEO", "Zeměpisná šířka i délka musí být zadány společně.");
      if (r.lat() < -90 || r.lat() > 90 || r.lon() < -180 || r.lon() > 180)
        throw ApiException.badRequest("INVALID_GEO", "Neplatné souřadnice.");
      l.setLat(r.lat()); l.setLon(r.lon());
    }
    l.setSellerTypeSnapshot(me.getSellerType());
    l.setStatus("active");
    l.setCreatedAt(OffsetDateTime.now());
    return listings.save(l);
  }

  @Transactional
  public Listing update(Long id, ListingUpdate r) {
    User me = current.require();
    Listing l = listings.findById(id).orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!l.getSellerId().equals(me.getId())) throw ApiException.forbidden("NOT_OWNER", "Nejste vlastníkem inzerátu.");
    if (!"active".equals(l.getStatus())) throw ApiException.badRequest("LISTING_NOT_ACTIVE", "Lze upravit jen aktivní inzerát.");
    if (r.title() != null) {
      if (r.title().strip().isEmpty()) throw ApiException.badRequest("INVALID_TITLE", "Název nesmí být prázdný.");
      l.setTitle(r.title().strip());
    }
    if (r.description() != null) {
      if (r.description().strip().isEmpty()) throw ApiException.badRequest("INVALID_DESCRIPTION", "Popis nesmí být prázdný.");
      l.setDescription(r.description().strip());
    }
    if (r.priceCzk() != null) {
      BigDecimal newPrice = PriceRules.normalize(r.priceCzk());
      BigDecimal oldPrice = l.getPriceCzk();
      sellers.requirePublishableForListingUpdate(me, oldPrice, l.getCreatedAt(), newPrice);
      l.setPriceCzk(newPrice);
      // Upozornění na zlevnění těm, kdo mají inzerát v oblíbených (jen při poklesu ceny).
      if (newPrice.compareTo(oldPrice) < 0) {
        notificationService.notifyPriceDrop(l, oldPrice, newPrice);
      }
    }
    if (r.category() != null) {
      if (r.category().strip().isEmpty()) throw ApiException.badRequest("INVALID_CATEGORY", "Vyberte kategorii.");
      l.setCategory(r.category().strip());
    }
    if (r.condition() != null) {
      if (r.condition().strip().isEmpty()) throw ApiException.badRequest("INVALID_CONDITION", "Vyberte stav.");
      l.setConditionValue(r.condition().strip());
    }
    if (r.city() != null) {
      if (r.city().strip().isEmpty()) throw ApiException.badRequest("INVALID_CITY", "Zadejte město.");
      l.setCity(r.city().strip());
    }
    // Poloha jen jako pár, ve validním rozsahu (stejně jako při vytvoření).
    if (r.lat() != null || r.lon() != null) {
      if (r.lat() == null || r.lon() == null)
        throw ApiException.badRequest("INVALID_GEO", "Zeměpisná šířka i délka musí být zadány společně.");
      if (r.lat() < -90 || r.lat() > 90 || r.lon() < -180 || r.lon() > 180)
        throw ApiException.badRequest("INVALID_GEO", "Neplatné souřadnice.");
      l.setLat(r.lat()); l.setLon(r.lon());
    }
    return listings.save(l);
  }

  @Transactional
  public Listing updatePriceForAcceptedOffer(Listing listing, User seller, BigDecimal newPrice) {
    if (!listing.getSellerId().equals(seller.getId()))
      throw ApiException.forbidden("NOT_OWNER", "Nejste vlastníkem inzerátu.");
    if (!"active".equals(listing.getStatus()))
      throw ApiException.conflict("LISTING_NOT_ACTIVE", "Cenu lze změnit jen u aktivního inzerátu.");
    BigDecimal price = PriceRules.normalize(newPrice);
    BigDecimal oldPrice = listing.getPriceCzk();
    sellers.requirePublishableForListingUpdate(seller, oldPrice, listing.getCreatedAt(), price);
    listing.setPriceCzk(price);
    if (price.compareTo(oldPrice) < 0) {
      notificationService.notifyPriceDrop(listing, oldPrice, price);
    }
    return listings.save(listing);
  }

  @Transactional
  public void delete(Long id) {
    User me = current.require();
    Listing l = listings.findById(id).orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!l.getSellerId().equals(me.getId())) throw ApiException.forbidden("NOT_OWNER", "Nejste vlastníkem inzerátu.");
    if (reservations.existsByListingIdAndStatus(id, Reservation.CONFIRMED)) {
      throw ApiException.conflict("LISTING_RESERVED", "Inzerát s potvrzenou rezervací nelze smazat — rezervaci nejdřív zrušte.");
    }
    // Čekající (pending) rezervace smazáním inzerátu zanikají, blokující je jen potvrzená.
    OffsetDateTime now = OffsetDateTime.now();
    for (Reservation r : reservations.findByListingIdAndStatusIn(id, ReservationService.ACTIVE)) {
      r.setStatus(Reservation.CANCELLED);
      r.setClosedAt(now);
      reservations.save(r);
    }
    // Fotky jsou osobní obsah bez DAC7 hodnoty — při smazání inzerátu mizí hned.
    images.deleteAll(images.findByListingIdOrderBySortOrderAscIdAsc(id));
    l.setStatus("deleted"); // soft-delete řádku kvůli vazbám, transakce zustavaji
    listings.save(l);
  }

  public Listing get(Long id, Long viewerId) {
    Listing l = listings.findById(id)
            .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));

    if ("removed".equals(l.getStatus()) || "deleted".equals(l.getStatus())) {
      throw ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen.");
    }

    if ("active".equals(l.getStatus())) {
      return l;
    }

    if ("completed".equals(l.getStatus())) {
      if (viewerId != null && canViewCompleted(l, viewerId)) {
        return l;
      }
      throw ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen.");
    }
    throw ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen.");
  }

  public RightsInfo rightsInfo(Long id, Long viewerId) {
    Listing l = get(id, viewerId);
    boolean trader = "trader".equals(l.getSellerTypeSnapshot());
    String cs = trader
            ? "Prodejce je obchodník – máte 14denní právo na odstoupení od smlouvy dle § 1829 OZ (není-li výjimka dle § 1837)."
            : "Prodejce je soukromá osoba – 14denní odstoupení se neuplatní.";
    return new RightsInfo(trader, l.getSellerTypeSnapshot(), cs);
  }

  public static final int MAX_IMAGES_PER_LISTING = 10;

  @Transactional
  public ListingImage addImage(Long listingId, MultipartFile file) {
    User me = current.require();
    // Řádkový zámek serializuje souběžné nahrávání (cap počtu fotek, sortOrder).
    Listing l = listings.findByIdForUpdate(listingId).orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!l.getSellerId().equals(me.getId())) throw ApiException.forbidden("NOT_OWNER", "Nejste vlastníkem inzerátu.");
    if (!"active".equals(l.getStatus())) throw ApiException.conflict("LISTING_NOT_ACTIVE", "Fotografie lze nahrávat jen k aktivnímu inzerátu.");
    if (file == null || file.isEmpty()) throw ApiException.badRequest("EMPTY_FILE", "Soubor je prázdný.");
    if (file.getSize() > 5 * 1024 * 1024) throw ApiException.badRequest("FILE_TOO_LARGE", "Obrázek je větší než 5 MB.");
    String mime = file.getContentType() == null ? "" : file.getContentType().toLowerCase();
    if (!ALLOWED_MIME.contains(mime)) throw ApiException.badRequest("INVALID_MIME", "Povolen je pouze image/jpeg, image/png nebo image/webp.");
    byte[] raw;
    try {
      raw = file.getBytes();
    } catch (Exception e) {
      throw ApiException.badRequest("UPLOAD_FAILED", "Nahrání obrázku selhalo.");
    }
    // Deklarovaný typ musí odpovídat obsahu (magické hlavičky), ne jen hlavičce požadavku.
    if (!mime.equals(sniffImageMime(raw))) {
      throw ApiException.badRequest("INVALID_MIME", "Obsah souboru neodpovídá deklarovanému typu obrázku.");
    }
    List<ListingImage> existing = images.findByListingIdOrderBySortOrderAscIdAsc(listingId);
    if (existing.size() >= MAX_IMAGES_PER_LISTING) {
      throw ApiException.badRequest("IMAGE_LIMIT", "Inzerát může mít nejvýše " + MAX_IMAGES_PER_LISTING + " fotografií.");
    }
    Stripped s = stripMetadata(raw, mime);
    ListingImage img = new ListingImage();
    img.setListingId(listingId);
    img.setData(s.data());
    img.setMime(s.mime());
    img.setSortOrder(existing.size());
    img.setWidth(s.width());
    img.setHeight(s.height());
    // Odvozené velikosti z téhož dekódování; jejich selhání nesmí zvrhat upload
    // (chybějící varianta řeší při čtení fallback na full — viz getImage).
    img.setThumbData(tryVariant(() -> ImageVariants.thumb(s.image())));
    img.setMediumData(tryVariant(() -> ImageVariants.medium(s.image())));
    return images.save(img);
  }

  private static byte[] tryVariant(VariantSupplier supplier) {
    try {
      return supplier.get();
    } catch (Exception e) {
      return null;
    }
  }

  @FunctionalInterface
  private interface VariantSupplier {
    byte[] get() throws Exception;
  }

  /** Výsledek stripMetadata: uložena data + dekódované pixely pro odvozené velikosti. */
  record Stripped(byte[] data, String mime, BufferedImage image, int width, int height) {
  }

  /** MIME obrázku podle magické hlavičky; null = nerozpoznaný formát. */
  static String sniffImageMime(byte[] b) {
    if (b == null || b.length < 4) return null;
    if (b[0] == (byte) 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
    if (b[0] == (byte) 0xFF && b[1] == (byte) 0xD8 && b[2] == (byte) 0xFF) return "image/jpeg";
    if (b.length >= 12 && b[0] == 'R' && b[1] == 'I' && b[2] == 'F' && b[3] == 'F'
        && b[8] == 'W' && b[9] == 'E' && b[10] == 'B' && b[11] == 'P') return "image/webp";
    return null;
  }

  /**
   * Kanonická normalizace uploadu: ověří rozměry, dekóduje pixely a full
   * fotku ukládá jako JPEG bez metadat, max {@link ImageVariants#FULL_MAX_SIDE}
   * px, s bílým pozadím místo alfy — S VELKOU VÝJIMKOU: „čistý" JPEG (žádné
   * APP1/APP13 segmenty, tedy ani EXIF/GPS) v limitu rozměrů se uloží bez
   * překódování, protože klient ho už komprimuje a druhý ztrátový průchod
   * by jen ublížil kvalitě. PNG/WebP a JPEG s metadaty nebo nad limitem se
   * vždy překódují. EXIF orientaci (JPEG APP1, PNG eXIf, WebP EXIF — čte
   * metadata-extractor) aplikuje {@link ImageVariants#orient} u všech
   * formátů. Selhání dekódování = chyba, nikdy neuložíme neznámý obsah.
   * Dekódované pixely se vrací dál, aby šly bez druhého dekódování odvodit
   * thumb/medium.
   */
  static Stripped stripMetadata(byte[] bytes, String mime) {
    String format = mime.endsWith("png") ? "png" : mime.endsWith("webp") ? "webp" : "jpeg";
    try {
      var readers = ImageIO.getImageReadersByFormatName(format);
      if (!readers.hasNext()) throw ApiException.badRequest("INVALID_IMAGE", "Soubor není platný obrázek.");
      var reader = readers.next();
      try (var input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
        reader.setInput(input);
        int width = reader.getWidth(0);
        int height = reader.getHeight(0);
        if (width <= 0 || height <= 0 || width > 8000 || height > 8000
            || (long) width * height > 40_000_000L) {
          throw ApiException.badRequest("INVALID_IMAGE", "Obrázek má neplatné nebo příliš velké rozměry.");
        }
        BufferedImage img = reader.read(0);
        if (img == null) throw ApiException.badRequest("INVALID_IMAGE", "Soubor není platný obrázek.");
        // Čistý JPEG v limitu: bez metadat ani škálování → uložit bajty jako jsou.
        if ("jpeg".equals(format) && !ImageOrientation.hasMetadata(bytes)
            && ImageVariants.fitsIn(img.getWidth(), img.getHeight(), ImageVariants.FULL_MAX_SIDE)) {
          return new Stripped(bytes, "image/jpeg", img, width, height);
        }
        int orientation = ImageOrientation.orientation(bytes);
        if (orientation > 1) {
          img = ImageVariants.orient(img, orientation);
        }
        byte[] data = ImageVariants.full(img);
        if (data.length == 0) {
          throw ApiException.badRequest("INVALID_IMAGE", "Obrázek se nepodařilo převést do bezpečného formátu.");
        }
        int[] dims = ImageVariants.fitDimensions(img.getWidth(), img.getHeight(), ImageVariants.FULL_MAX_SIDE);
        return new Stripped(data, "image/jpeg", img, dims[0], dims[1]);
      } finally {
        reader.dispose();
      }
    } catch (ApiException e) { throw e; }
    catch (Exception e) {
      throw ApiException.badRequest("INVALID_IMAGE", "Soubor není platný obrázek.");
    }
  }

  @Transactional
  public void deleteImage(Long listingId, Long imgId) {
    User me = current.require();
    Listing l = listings.findById(listingId).orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!l.getSellerId().equals(me.getId())) throw ApiException.forbidden("NOT_OWNER", "Nejste vlastníkem inzerátu.");
    ListingImage img = images.findById(imgId).orElseThrow(() -> ApiException.notFound("IMAGE_NOT_FOUND", "Obrázek nenalezen."));
    if (!img.getListingId().equals(listingId)) throw ApiException.badRequest("IMAGE_MISMATCH", "Obrázek nepatří k inzerátu.");
    images.delete(img);
  }

  /** Fotka vRequested velikosti — data + mime (varianty jsou vždy JPEG). */
  public record ServedImage(byte[] data, String mime) {
  }

  private static final Set<String> VARIANTS = Set.of("full", "thumb", "medium");

  /**
   * Načte fotku vRequested velikosti (?variant=thumb|medium, bez parametru = full).
   * Fallback: thumb → medium → full, takže staré fotky (před migrací V17, bez
   * variant) fungují okamžitě. Chybějící varianta se lakově doplní z plných dat
   * a uloží (lazy backfill); selhání generání není chyba requestu — spadne
   * zpět na menší/full velikost.
   */
  @Transactional
  public ServedImage getImage(Long listingId, Long imgId, Long viewerId, String variant) {
    ListingImage img = images.findById(imgId)
            .orElseThrow(() -> ApiException.notFound("IMAGE_NOT_FOUND", "Obrázek nenalezen."));
    if (!img.getListingId().equals(listingId))
      throw ApiException.badRequest("IMAGE_MISMATCH", "Obrázek nepatří k inzerátu.");
    get(listingId, viewerId);
    String v = variant == null || variant.isBlank() ? "full" : variant.toLowerCase();
    if (!VARIANTS.contains(v))
      throw ApiException.badRequest("INVALID_VARIANT", "Neznámá velikost obrázku.");
    if ("thumb".equals(v)) {
      byte[] t = variantData(img, true);
      if (t != null) return new ServedImage(t, "image/jpeg");
    }
    if ("thumb".equals(v) || "medium".equals(v)) {
      byte[] m = variantData(img, false);
      if (m != null) return new ServedImage(m, "image/jpeg");
    }
    return new ServedImage(img.getData(), img.getMime());
  }

  /** Varianta z řádku, event. lazy backfill z plných dat; null = nelze (fallback). */
  private byte[] variantData(ListingImage img, boolean thumb) {
    byte[] existing = thumb ? img.getThumbData() : img.getMediumData();
    if (existing != null) return existing;
    try {
      BufferedImage src = ImageIO.read(new ByteArrayInputStream(img.getData()));
      if (src == null) return null;
      byte[] generated = thumb ? ImageVariants.thumb(src) : ImageVariants.medium(src);
      if (thumb) img.setThumbData(generated);
      else img.setMediumData(generated);
      // Entita je v transakci spravovaná — uložení zajistí dirty-checkingu.
      return generated;
    } catch (Exception e) {
      return null;
    }
  }

  /** Vlastní inzeráty přihlášeného (vč. dokončených/prodaných; bez soft-smazaných). */
  @Transactional(readOnly = true)
  public Page<Map<String, Object>> mine(Long cursor, int limit) {
    User me = current.require();
    limit = Math.min(Math.max(limit, 1), 50);
    List<Listing> rows = cursor == null
        ? listings.findBySellerIdAndStatusNotOrderByIdDesc(me.getId(), "deleted", PageRequest.of(0, limit + 1))
        : listings.findBySellerIdAndStatusNotAndIdLessThanOrderByIdDesc(me.getId(), "deleted", cursor, PageRequest.of(0, limit + 1));
    return toPage(rows, limit);
  }

  public Page<Map<String, Object>> feed(Long cursor, int limit) {
    limit = Math.min(Math.max(limit, 1), 50);
    List<Listing> rows = cursor == null
        ? listings.findByStatusOrderByIdDesc("active", PageRequest.of(0, limit + 1))
        : listings.findByStatusAndIdLessThanOrderByIdDesc("active", cursor, PageRequest.of(0, limit + 1));
    return toPage(rows, limit);
  }

  public Page<Map<String, Object>> toPage(List<Listing> rows, int limit) {
    String next = null;
    List<Listing> page = rows;
    if (rows.size() > limit) {
      page = rows.subList(0, limit);
      next = String.valueOf(page.get(page.size() - 1).getId());
    }
    List<Map<String, Object>> data = toMaps(page);
    return new Page<>(data, next);
  }

  /** Rychlé doplnění formuláře: odhad kategorie z názvu + medián ceny v kategorii. */
  @Transactional(readOnly = true)
  public Map<String, Object> suggest(String title, String category) {
    String guess = guessCategory(title);
    String cat = (category != null && !category.isBlank()) ? category.strip() : guess;
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("categoryGuess", guess);
    out.put("category", cat);
    if (cat == null || cat.isBlank()) {
      out.put("medianPriceCzk", null);
      out.put("sampleSize", 0);
      return out;
    }
    List<Listing> rows = listings.findByStatusAndCategory("active", cat,
        PageRequest.of(0, 200));
    List<BigDecimal> prices = rows.stream().map(Listing::getPriceCzk)
        .filter(Objects::nonNull).sorted().toList();
    out.put("sampleSize", prices.size());
    out.put("medianPriceCzk", prices.isEmpty() ? null : prices.get(prices.size() / 2));
    return out;
  }

  private static final List<Map.Entry<String, List<String>>> CATEGORY_KEYWORDS = List.of(
      Map.entry("elektronika", List.of("iphone", "telefon", "mobil", "notebook", "laptop", "pc", "monitor",
          "televize", "tv", "konzole", "playstation", "xbox", "nintendo", "sluchátk", "sluchatk",
          "reproduktor", "fotoaparát", "fotoaparat", "kamera", "tiskárn", "tiskarn", "tablet", "ipad",
          "nabíječk", "nabijeck", "klávesnic", "klavesnic", "myš", "apple", "samsung")),
      Map.entry("sport", List.of("kolo", "koloběžk", "kolobezk", "lyž", "lyz", "snowboard", "brusl",
          "fotbal", "hokej", "tenis", "posilov", "čink", "cink", "stan", "kemp", "turistik",
          "batoh", "golf", "kajak", "paddleboard", "běžeck", "bezeck", "fitness")),
      Map.entry("nabytok", List.of("stůl", "stul", "židl", "zidl", "skříň", "skrin", "postel",
          "pohovka", "gauč", "gauc", "křesl", "kresl", "komoda", "police", "polic", "nábyt",
          "nabyt", "lamp", "kuchyň", "kuchyn", "matrac", "koberec")),
      Map.entry("moda", List.of("bunda", "kabát", "kabat", "kalhot", "džín", "dzin", "tričk", "trick",
          "mikina", "šat", "sukn", "bot", "tenisk", "lodičk", "lodick", "kabelk", "brašn", "brasn",
          "hodink", "brýl", "bryl", "vintage", "kožen", "kozen", "nike", "adidas", "zara")),
      Map.entry("auto", List.of("auto", "motork", "motocykl", "pneu", "kola alu", "disk", "náhradn",
          "nahradn", "střech", "strech", "nosíč", "nosic", "autosedačk", "autoseda", "škoda",
          "skoda", "vw", "bmw", "audi", "ford", "kol ", "pneumatik")),
      Map.entry("dum", List.of("sekačk", "sekack", "vrtačk", "vrtack", "pila", "nářad", "narad",
          "gril", "bazén", "bazen", "květin", "kvetin", "zahrad", "trávník", "travnik", "kotel",
          "krb", "pračk", "prack", "lednic", "mrazák", "mrazak", "sporák", "sporak", "nádob",
          "nadob", "vysavač", "vysavac")));

  static String guessCategory(String title) {
    if (title == null || title.isBlank()) return "";
    String t = title.strip().toLowerCase();
    String best = "";
    int bestScore = 0;
    for (var e : CATEGORY_KEYWORDS) {
      int score = 0;
      for (String kw : e.getValue()) {
        if (t.contains(kw)) score += kw.length() >= 5 ? 2 : 1;
      }
      if (score > bestScore) { bestScore = score; best = e.getKey(); }
    }
    return bestScore > 0 ? best : "ostatni";
  }

  private boolean canViewCompleted(Listing l, Long viewerId) {
    if (viewerId.equals(l.getSellerId())) return true;
    return transactions.existsByListingIdAndBuyerId(l.getId(), viewerId);
  }

  public Map<String, Object> toMap(Listing l) {
    return toMaps(List.of(l)).get(0);
  }

  /** Dávková varianta toMap — jména prodejců a obrázky se načítají jednou pro celou stránku. */
  public List<Map<String, Object>> toMaps(List<Listing> listingsPage) {
    if (listingsPage.isEmpty()) return List.of();
    List<Long> listingIds = listingsPage.stream().map(Listing::getId).distinct().toList();
    Map<Long, String> sellerNames = new HashMap<>();
    users.findAllById(listingsPage.stream().map(Listing::getSellerId).distinct().toList())
        .forEach(u -> sellerNames.put(u.getId(), u.getDisplayName()));
    Map<Long, List<Map<String, Object>>> imagesByListing = new HashMap<>();
    // Lehká projekce bez binárních sloupců — seznamové dotazy tahají jen metadata.
    for (ImageMeta img : images.findMetaByListingIdIn(listingIds)) {
      imagesByListing.computeIfAbsent(img.getListingId(), k -> new ArrayList<>())
          .add(imageMeta(img));
    }
    // Aktivní potvrzená rezervace: inzerát zůstává v nabídce (active), jen nese příznak rezervace.
    Map<Long, Long> reservedByListing = new HashMap<>();
    for (Reservation r : reservations.findByListingIdInAndStatus(listingIds, Reservation.CONFIRMED)) {
      reservedByListing.putIfAbsent(r.getListingId(), r.getBuyerId());
    }
    Map<Long, String> reservedBuyerNames = new HashMap<>();
    if (!reservedByListing.isEmpty()) {
      users.findAllById(new HashSet<>(reservedByListing.values()))
          .forEach(u -> reservedBuyerNames.put(u.getId(), u.getDisplayName()));
    }
    Long viewerId = current.optionalId();
    List<Map<String, Object>> out = new ArrayList<>(listingsPage.size());
    for (Listing l : listingsPage) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", l.getId());
      m.put("sellerId", l.getSellerId());
      m.put("sellerName", sellerNames.get(l.getSellerId()));
      m.put("title", l.getTitle());
      m.put("description", l.getDescription());
      m.put("priceCzk", l.getPriceCzk().setScale(PriceRules.SCALE));
      m.put("category", l.getCategory());
      m.put("condition", l.getConditionValue());
      m.put("city", l.getCity());
      boolean viewerIsSeller = viewerId != null && viewerId.equals(l.getSellerId());
      // Přesné souřadnice vidí jen vlastník inzerátu (potřebuje je pro editaci);
      // ostatní dostávají hrubou polohu ~1 km, aby adresa prodávajícího neunikla.
      m.put("lat", viewerIsSeller ? l.getLat() : coarse(l.getLat()));
      m.put("lon", viewerIsSeller ? l.getLon() : coarse(l.getLon()));
      m.put("sellerType", l.getSellerTypeSnapshot());
      m.put("status", l.getStatus());
      m.put("createdAt", l.getCreatedAt());
      m.put("images", imagesByListing.getOrDefault(l.getId(), List.of()));
      Long reservedBuyerId = reservedByListing.get(l.getId());
      boolean reserved = reservedBuyerId != null;
      m.put("reserved", reserved);
      boolean viewerIsBuyer = viewerId != null && viewerId.equals(reservedBuyerId);
      m.put("reservedForMe", reserved && viewerIsBuyer);
      if (reserved && (viewerIsSeller || viewerIsBuyer)) {
        m.put("reservedBuyerId", reservedBuyerId);
      }
      if (reserved && viewerIsSeller) {
        m.put("reservedBuyerName", reservedBuyerNames.get(reservedBuyerId));
      }
      out.add(m);
    }
    return out;
  }

  /**
   * Zaokrouhlení souřadnice na ~1 km (2 desetinná místa) pro diváky, kteří inzerát
   * nevlastní — mapa ve frontendu zobrazuje město (zoom 12), rozlišení na metrech
   * proto nikde není potřeba a přesná poloha by prozrazovala adresu prodávajícího.
   */
  static Double coarse(Double value) {
    return value == null ? null : Math.round(value * 100.0) / 100.0;
  }

  /** Metadata obrázku pro JSON seznamů (id/mime/pořadí + dostupnost variant a rozměry). */
  static Map<String, Object> imageMeta(ImageMeta img) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", img.getId());
    m.put("mime", img.getMime());
    m.put("sortOrder", img.getSortOrder());
    m.put("hasThumb", img.getHasThumb());
    m.put("hasMedium", img.getHasMedium());
    if (img.getWidth() != null) {
      m.put("width", img.getWidth());
      m.put("height", img.getHeight());
    }
    return m;
  }
}
