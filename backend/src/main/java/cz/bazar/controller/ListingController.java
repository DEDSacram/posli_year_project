package cz.bazar.controller;

import cz.bazar.dto.CommonDtos.Page;
import cz.bazar.dto.ListingDtos.ImageUploadResponse;
import cz.bazar.dto.ListingDtos.ListingCreateRequest;
import cz.bazar.dto.ListingDtos.ListingResponse;
import cz.bazar.dto.ListingDtos.ListingUpdateRequest;
import cz.bazar.dto.ListingDtos.RightsInfo;
import cz.bazar.dto.ListingDtos.SuggestResponse;
import cz.bazar.service.CurrentUserService;
import cz.bazar.service.ListingService;
import cz.bazar.service.SearchService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.util.Map;
import java.util.concurrent.TimeUnit;

@RestController
@RequiredArgsConstructor
@RequestMapping("/listings")
public class ListingController {
  private final ListingService listings;
  private final SearchService search;
  private final CurrentUserService current;

  @PostMapping
  public ResponseEntity<ListingResponse> create(@Valid @RequestBody ListingCreateRequest r) {
    var l = listings.create(r);
    return ResponseEntity.status(201).body(listings.toResponse(l));
  }

  /** Vlastní inzeráty přihlášeného (stránkované kurzorem). */
  @GetMapping("/mine")
  public Page<ListingResponse> mine(
      @RequestParam(required = false) Long cursor,
      @RequestParam(defaultValue = "20") int limit) {
    return listings.mine(cursor, limit);
  }

  @GetMapping("/{id}")
  public ListingResponse get(@PathVariable Long id) {
    return listings.toResponse(listings.get(id, current.optionalId()));
  }

  @PutMapping("/{id}")
  public ListingResponse update(@PathVariable Long id, @Valid @RequestBody ListingUpdateRequest r) {
    return listings.toResponse(listings.update(id, r));
  }

  @DeleteMapping("/{id}")
  public ResponseEntity<Map<String, String>> delete(@PathVariable Long id) {
    listings.delete(id);
    return ResponseEntity.ok(Map.of("status", "deleted"));
  }

  @PostMapping("/{id}/images")
  public ResponseEntity<ImageUploadResponse> addImage(@PathVariable Long id,
      @RequestParam("file") MultipartFile file) {
    var img = listings.addImage(id, file);
    return ResponseEntity.status(201)
        .body(new ImageUploadResponse(img.getId(), img.getMime(), img.getSortOrder()));
  }

  @DeleteMapping("/{id}/images/{imgId}")
  public ResponseEntity<Map<String, String>> deleteImage(@PathVariable Long id, @PathVariable Long imgId) {
    listings.deleteImage(id, imgId);
    return ResponseEntity.ok(Map.of("status", "deleted"));
  }

  @GetMapping("/{listingId}/images/{imgId}")
  public ResponseEntity<byte[]> getImage(@PathVariable Long listingId,
                                         @PathVariable Long imgId,
                                         @RequestParam(required = false) String variant) {
    var img = listings.getImage(listingId, imgId, current.optionalId(), variant);
    return ResponseEntity.ok()
            .contentType(MediaType.parseMediaType(img.mime()))
            // Varianty se nemění — browser si je může odložit. Cache je private, protože
            // u dokončených inzerátů se obsah liší podle diváka (vidí je jen účastníci
            // prodeje), sdílené cache proto musí zůstat stranou. Obrázky aktivních
            // inzerátů jsou záměrně veřejné (permitAll v SecurityConfig); odstraněné,
            // smazané i dokončené cizím editorům service vrátí 404.
            .cacheControl(CacheControl.empty().cachePrivate().maxAge(1, TimeUnit.DAYS))
            .eTag("\"" + imgId + "-" + (variant == null ? "full" : variant) + "\"")
            .body(img.data());
  }

  @GetMapping("/{id}/rights-info")
  public RightsInfo rightsInfo(@PathVariable Long id) {
    return listings.rightsInfo(id, current.optionalId());
  }

  @GetMapping("/search")
  public Page<ListingResponse> search(
      @RequestParam(required = false) String q,
      @RequestParam(required = false) String category,
      @RequestParam(required = false) BigDecimal minPrice,
      @RequestParam(required = false) BigDecimal maxPrice,
      @RequestParam(required = false) Double lat,
      @RequestParam(required = false) Double lon,
      @RequestParam(required = false) Double radiusKm,
      @RequestParam(defaultValue = "relevance") String sort,
      @RequestParam(required = false) String cursor,
      @RequestParam(defaultValue = "20") int limit) {
    return search.search(q, category, minPrice, maxPrice, lat, lon, radiusKm, sort, cursor, limit);
  }

  @GetMapping("/feed")
  public Page<ListingResponse> feed(@RequestParam(required = false) Long cursor,
      @RequestParam(defaultValue = "20") int limit) {
    return listings.feed(cursor, limit);
  }

  @GetMapping("/suggest")
  public SuggestResponse suggest(@RequestParam(required = false) String title,
      @RequestParam(required = false) String category) {
    return listings.suggest(title, category);
  }
}
