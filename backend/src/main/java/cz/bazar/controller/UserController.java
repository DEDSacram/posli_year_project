package cz.bazar.controller;

import cz.bazar.dto.CommonDtos.Page;
import cz.bazar.dto.UserDtos.BadgesResponse;
import cz.bazar.dto.UserDtos.ConsentCreateRequest;
import cz.bazar.dto.UserDtos.ConsentResponse;
import cz.bazar.dto.UserDtos.ConsentStateResponse;
import cz.bazar.dto.UserDtos.Dac7StatusResponse;
import cz.bazar.dto.UserDtos.LocationUpdateRequest;
import cz.bazar.dto.UserDtos.RatingResponse;
import cz.bazar.dto.UserDtos.ReviewResponse;
import cz.bazar.dto.UserDtos.SellerInfoRequest;
import cz.bazar.dto.UserDtos.SellerInfoResponse;
import cz.bazar.dto.UserDtos.SellerLocationResponse;
import cz.bazar.dto.UserDtos.UserProfileResponse;
import cz.bazar.dto.UserDtos.VerificationStateResponse;
import cz.bazar.service.*;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;

@RestController
public class UserController {
  private final UserService users;
  private final SellerService sellers;
  private final ReviewService reviews;
  private final GdprService gdpr;

  public UserController(UserService users, SellerService sellers, ReviewService reviews, GdprService gdpr) {
    this.users = users; this.sellers = sellers; this.reviews = reviews; this.gdpr = gdpr;
  }

  @GetMapping("/users/{id}")
  public UserProfileResponse profile(@PathVariable Long id) { return users.publicProfile(id); }

  @GetMapping("/users/{id}/badges")
  public BadgesResponse badges(@PathVariable Long id) { return users.badges(id); }

  @GetMapping("/users/{id}/rating")
  public RatingResponse rating(@PathVariable Long id) { return users.rating(id); }

  @GetMapping("/users/{id}/reviews")
  public Page<ReviewResponse> userReviews(@PathVariable Long id,
      @RequestParam(defaultValue = "seller") String role,
      @RequestParam(required = false) Long cursor, @RequestParam(defaultValue = "20") int limit) {
    return reviews.visibleForUser(id, role, cursor, limit);
  }

  @GetMapping("/users/me/seller-info")
  public SellerInfoResponse sellerInfo() { return sellers.mySellerInfo(); }

  @PatchMapping("/users/me/seller-info")
  public ResponseEntity<Map<String, String>> sellerInfo(@Valid @RequestBody SellerInfoRequest r) {
    sellers.saveSellerInfo(r);
    return ResponseEntity.ok(Map.of("status", "ok"));
  }

  @PostMapping("/users/me/id-document")
  public ResponseEntity<Map<String, String>> idDocument(@RequestParam("file") MultipartFile file) {
    sellers.uploadIdDocument(file);
    return ResponseEntity.ok(Map.of("status", "ok"));
  }

  @GetMapping("/seller/me/dac7-status")
  public Dac7StatusResponse dac7Status() { return sellers.dac7Status(); }

  /** Stav administrátorového ověření dokladu obchodníka (jen prodejce, bez daňových údajů). */
  @GetMapping("/seller/me/verification")
  public VerificationStateResponse myVerification() { return sellers.myVerification(); }

  @GetMapping("/seller/me/location")
  public SellerLocationResponse myLocation() { return sellers.myLocation(); }

  @PatchMapping("/seller/me/location")
  public ResponseEntity<SellerLocationResponse> saveLocation(@Valid @RequestBody LocationUpdateRequest r) {
    return ResponseEntity.ok(sellers.saveLocation(r));
  }

  @GetMapping("/users/me/export")
  public Map<String, Object> exportMe() { return gdpr.exportMe(); }

  @DeleteMapping("/users/me")
  public ResponseEntity<Map<String, String>> deleteMe() {
    gdpr.softDeleteMe();
    return ResponseEntity.ok(Map.of("status", "deleted"));
  }

  @GetMapping("/consents")
  public ConsentStateResponse consents() { return gdpr.myConsents(); }

  @PostMapping("/consents")
  public ResponseEntity<ConsentResponse> consent(@Valid @RequestBody ConsentCreateRequest r) {
    var c = gdpr.consent(r);
    return ResponseEntity.status(201)
        .body(new ConsentResponse(c.getId(), c.getPurpose(), c.isGranted()));
  }
}
