package cz.bazar.controller;

import cz.bazar.dto.TransactionDtos.DealOverviewResponse;
import cz.bazar.dto.TransactionDtos.TransactionResponse;
import cz.bazar.dto.TransactionDtos.WithdrawalRequest;
import cz.bazar.dto.TransactionDtos.WithdrawalRightsResponse;
import cz.bazar.dto.CommonDtos.Page;
import cz.bazar.dto.UserDtos.DisputeCreateRequest;
import cz.bazar.dto.UserDtos.DisputeResponse;
import cz.bazar.dto.UserDtos.ReviewCreateRequest;
import cz.bazar.dto.UserDtos.ReviewResponse;
import cz.bazar.dto.UserDtos.ReviewResponseCreateRequest;
import cz.bazar.service.DisputeService;
import cz.bazar.service.ReviewService;
import cz.bazar.service.TransactionService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

/** Transakce, hodnocení, námitky proti hodnocení a právo spotřebitele na odstoupení. */
@RestController
public class TransactionController {
  private final TransactionService transactions;
  private final ReviewService reviews;
  private final DisputeService disputes;

  public TransactionController(TransactionService transactions, ReviewService reviews,
                               DisputeService disputes) {
    this.transactions = transactions; this.reviews = reviews; this.disputes = disputes;
  }

  @GetMapping("/transactions/mine")
  public Page<TransactionResponse> mine(@RequestParam(defaultValue = "all") String role) {
    return new Page<>(transactions.mine(role), null);
  }

  /** Přehled obchodů — souhrn prodejů a nákupů včetně získaného hodnocení. */
  @GetMapping("/transactions/overview")
  public DealOverviewResponse overview() {
    return transactions.overview();
  }

  /** Právo spotřebitele na odstoupení od smlouvy (§ 1829 OZ). */
  @PostMapping("/transactions/{id}/withdraw")
  public TransactionResponse withdraw(@PathVariable Long id,
      @RequestBody(required = false) @Valid WithdrawalRequest r) {
    return transactions.toResponse(transactions.withdraw(id, r == null ? null : r.reason()));
  }

  @GetMapping("/transactions/{id}/withdrawal-rights")
  public WithdrawalRightsResponse withdrawalRights(@PathVariable Long id) {
    return transactions.withdrawalRights(id);
  }

  @PostMapping("/transactions/{id}/review")
  public ResponseEntity<ReviewResponse> review(@PathVariable Long id,
      @Valid @RequestBody ReviewCreateRequest r) {
    var rev = reviews.create(id, r);
    return ResponseEntity.status(201).body(reviews.toResponse(rev));
  }

  @PostMapping("/reviews/{id}/response")
  public ReviewResponse respond(@PathVariable Long id,
      @Valid @RequestBody ReviewResponseCreateRequest r) {
    return reviews.toResponse(reviews.respond(id, r));
  }

  /** Námitka prodejce proti hodnocení — podat smí jen hodnocený. */
  @PostMapping("/reviews/{id}/dispute")
  public ResponseEntity<DisputeResponse> dispute(@PathVariable Long id,
      @Valid @RequestBody DisputeCreateRequest r) {
    return ResponseEntity.status(201).body(disputes.toResponse(disputes.create(id, r.reason())));
  }

  /** Námitky podané přihlášeným prodejcem. */
  @GetMapping("/reviews/disputes/mine")
  public Map<String, Object> myDisputes() {
    return Map.of("data", disputes.mine());
  }
}
