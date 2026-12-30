package cz.bazar.controller;

import cz.bazar.dto.Dtos.TransactionCreate;
import cz.bazar.service.ReservationService;
import cz.bazar.service.TransactionService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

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
  public Map<String, Object> mine(@RequestParam(defaultValue = "all") String role) {
    List<Map<String, Object>> data = reservations.mine(role);
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", data);
    out.put("nextCursor", null);
    return out;
  }

  /** „Koupit nyní“ — založí pending rezervaci čekající na potvrzení prodejcem. */
  @PostMapping("/reservations")
  public ResponseEntity<Map<String, Object>> reserve(@Valid @RequestBody TransactionCreate r) {
    var result = reservations.reserve(r.listingId());
    Map<String, Object> out = reservations.toMap(result.reservation());
    // Klient pošle úvodní zprávu o rezervaci jen při skutečném vzniku rezervace.
    out.put("created", result.created());
    return ResponseEntity.status(201).body(out);
  }

  @PostMapping("/reservations/{id}/confirm")
  public Map<String, Object> confirm(@PathVariable Long id) {
    return reservations.toMap(reservations.confirm(id));
  }

  @PostMapping("/reservations/{id}/cancel")
  public Map<String, Object> cancel(@PathVariable Long id) {
    return reservations.toMap(reservations.cancel(id));
  }

  /** Dokončení potvrzené rezervace — vznikne completed transakce. */
  @PostMapping("/reservations/{id}/complete")
  public Map<String, Object> complete(@PathVariable Long id) {
    return transactions.toMap(reservations.complete(id));
  }
}
