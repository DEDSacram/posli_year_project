package cz.bazar.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/** DTO inzerátů: requesty (create/update) a odpovědi (feed, detail, vyhledávání, oblíbené). */
public class ListingDtos {

  public record ListingCreateRequest(
      @NotBlank @Size(min = 1, max = 200) String title,
      @NotBlank @Size(min = 1, max = 10000) String description,
      @NotNull @DecimalMin("0.01") @DecimalMax("100000000.00")
      @Digits(integer = 9, fraction = 2) BigDecimal priceCzk,
      @NotBlank @Size(min = 1, max = 50) String category,
      @NotBlank @Size(min = 1, max = 50) String condition,
      @NotBlank @Size(min = 1, max = 120) String city,
      Double lat, Double lon) {}

  public record ListingUpdateRequest(
      @Size(min = 1, max = 200) String title,
      @Size(min = 1, max = 10000) String description,
      @DecimalMin("0.01") @DecimalMax("100000000.00")
      @Digits(integer = 9, fraction = 2) BigDecimal priceCzk,
      @Size(min = 1, max = 50) String category,
      @Size(min = 1, max = 50) String condition,
      @Size(min = 1, max = 120) String city,
      Double lat, Double lon) {}

  /** Metadata obrázku pro JSON seznamů (id/mime/pořadí + dostupnost variant a rozměry). */
  public record ListingImageDto(
      Long id, String mime, Integer sortOrder, Boolean hasThumb, Boolean hasMedium,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer width,
      @JsonInclude(JsonInclude.Include.NON_NULL) Integer height) {}

  /**
   * Inzerát v feedu, detailu, vyhledávání i v oblíbených. Pole označená
   * NON_NULL se dnes do JSON dostávají jen některé endpointy (reservedBuyerId/Name
   * u rezervovaných inzerátů, savedPriceCzk/priceDrop u oblíbených se zlevněním) —
   * jinak se vynechají a tvar odpovídá dřívější mapě s podmíněnými klíči.
   */
  public record ListingResponse(
      Long id, Long sellerId, String sellerName, String title, String description,
      BigDecimal priceCzk, String category, String condition, String city,
      Double lat, Double lon, String sellerType, String status, OffsetDateTime createdAt,
      List<ListingImageDto> images, boolean reserved, boolean reservedForMe,
      @JsonInclude(JsonInclude.Include.NON_NULL) Long reservedBuyerId,
      @JsonInclude(JsonInclude.Include.NON_NULL) String reservedBuyerName,
      @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal savedPriceCzk,
      @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal priceDrop) {

    /** Kopie inzerátu pro GET /favorites/mine s badge zlevnění od uložení. */
    public ListingResponse withPriceDrop(BigDecimal savedPriceCzk, BigDecimal priceDrop) {
      return new ListingResponse(id, sellerId, sellerName, title, description, priceCzk,
          category, condition, city, lat, lon, sellerType, status, createdAt, images,
          reserved, reservedForMe, reservedBuyerId, reservedBuyerName, savedPriceCzk, priceDrop);
    }
  }

  /** Pahýl smazaného/odstraněného inzerátu v oblíbených — jen id a příznak. */
  public record RemovedListingResponse(Long id, boolean removed) {}

  /** Výsledek nahrání fotografie (POST /listings/{id}/images). */
  public record ImageUploadResponse(Long id, String mime, Integer sortOrder) {}

  /** Rychlé doplnění formuláře: odhad kategorie z názvu + medián ceny v kategorii. */
  public record SuggestResponse(String categoryGuess, String category,
                                BigDecimal medianPriceCzk, int sampleSize) {}

  /** Právo odstoupení spotřebitele u inzerátu (GET /listings/{id}/rights). */
  public record RightsInfo(boolean withdrawalApplies, String sellerType, String explanationCs) {}
}
