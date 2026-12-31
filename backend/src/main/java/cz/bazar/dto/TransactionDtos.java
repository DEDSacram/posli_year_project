package cz.bazar.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.OffsetDateTime;

/** DTO obchodů (transakcí), přehledů a práva na odstoupení. */
public class TransactionDtos {

  /** Tělo POST /reservations („koupit nyní“) — sdílí ho i dřívější POST /transactions. */
  public record TransactionCreateRequest(@NotNull Long listingId) {}

  public record WithdrawalRequest(@Size(max = 500) String reason) {}

  /** Souhrn obchodu v detailu konverzace (ChatService). */
  public record TransactionSummaryResponse(
      Long id, Long listingId, Long buyerId, Long sellerId, BigDecimal priceCzk,
      String status, OffsetDateTime completedAt, OffsetDateTime withdrawnAt,
      boolean confirmed, OffsetDateTime confirmedAt) {}

  /** Obchod v historii (GET /transactions/mine), po odstoupení a po dokončení rezervace. */
  public record TransactionResponse(
      Long id, Long listingId, String listingTitle, Long buyerId, Long sellerId,
      BigDecimal priceCzk, String status, String sellerType, OffsetDateTime completedAt,
      OffsetDateTime withdrawnAt, boolean confirmed, OffsetDateTime confirmedAt, String role,
      boolean hasReview, boolean hasMyReview) {}

  /** Právo spotřebitele na odstoupení od smlouvy u konkrétního obchodu (§ 1829 OZ). */
  public record WithdrawalRightsResponse(
      boolean applies, int days, OffsetDateTime completedAt, OffsetDateTime deadline,
      boolean eligible, String explanationCs) {}

  /** Přehled obchodů — strana prodávajícího (obsahuje tržby). */
  public record SellerOverviewSide(
      long reserved, long completed, long withdrawn, BigDecimal revenueCzk,
      double ratingAverage, long ratingCount) {}

  /** Přehled obchodů — strana kupujícího. */
  public record BuyerOverviewSide(
      long reserved, long completed, long withdrawn, double ratingAverage, long ratingCount) {}

  /** Přehled obchodů (GET /transactions/overview). */
  public record DealOverviewResponse(SellerOverviewSide asSeller, BuyerOverviewSide asBuyer) {}
}
