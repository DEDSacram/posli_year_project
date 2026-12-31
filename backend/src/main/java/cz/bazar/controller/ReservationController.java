package cz.bazar.controller;

import cz.bazar.dto.ChatDtos.ReservationResponse;
import cz.bazar.dto.CommonDtos.Page;
import cz.bazar.dto.TransactionDtos.TransactionCreateRequest;
import cz.bazar.service.ReservationService;
import cz.bazar.service.TransactionService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/** Rezervace inzerátu: pending → confirmed → completed (vznik transakce), případně cancelled/expired. */
@RestController
public class ReservationController {
  private final ReservationService reservations;
  private final TransactionService transactions;

  public ReservationController(ReservationService reservations, TransactionService transactions) {
    this.reservations = reservations;
    this.transactions = transactions;
  }

  @GetMapping("/reservations/mine")
  public Page<ReservationResponse> mine(@RequestParam(defaultValue = "all") String role) {
    return new Page<>(reservations.mine(role), null);
  }

  /** „Koupit nyní“ — založí pending rezervaci čekající na potvrzení prodejcem. */
  @PostMapping("/reservations")
  public ResponseEntity<ReservationResponse> reserve(@Valid @RequestBody TransactionCreateRequest r) {
    var result = reservations.reserve(r.listingId());
    // Klient pošle úvodní zprávu o rezervaci jen při skutečném vzniku rezervace.
    return ResponseEntity.status(201)
        .body(reservations.toResponse(result.reservation()).withCreated(result.created()));
  }

  @PostMapping("/reservations/{id}/confirm")
  public ReservationResponse confirm(@PathVariable Long id) {
    return reservations.toResponse(reservations.confirm(id));
  }

  @PostMapping("/reservations/{id}/cancel")
  public ReservationResponse cancel(@PathVariable Long id) {
    return reservations.toResponse(reservations.cancel(id));
  }

  /** Dokončení potvrzené rezervace — vznikne completed transakce. */
  @PostMapping("/reservations/{id}/complete")
  public cz.bazar.dto.TransactionDtos.TransactionResponse complete(@PathVariable Long id) {
    return transactions.toResponse(reservations.complete(id));
  }
}
