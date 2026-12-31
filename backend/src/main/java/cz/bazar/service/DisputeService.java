package cz.bazar.service;

import cz.bazar.domain.Review;
import cz.bazar.domain.ReviewDispute;
import cz.bazar.domain.User;
import cz.bazar.dto.UserDtos.DisputeResponse;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.ReviewDisputeRepository;
import cz.bazar.repository.ReviewRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * Námitky prodejce proti neférovému hodnocení („Námitky proti hodnocení“).
 * Podat smí jen hodnocený prodejce, a to nejvýše jednou otevřenou námitku na recenzi;
 * otevřenou námitku smí vyhodnotit jen admin.
 */
@Service
@RequiredArgsConstructor
public class DisputeService {
  private final ReviewDisputeRepository disputes;
  private final ReviewRepository reviews;
  private final CurrentUserService current;
  private final AuditService audit;
  private final IntegrityTxOps txOps;

  @Transactional
  public ReviewDispute create(Long reviewId, String reason) {
    User me = current.require();
    Review rev = reviews.findById(reviewId)
        .orElseThrow(() -> ApiException.notFound("REVIEW_NOT_FOUND", "Recenze nenalezena."));
    if (!rev.getRevieweeId().equals(me.getId()))
      throw ApiException.forbidden("NOT_REVIEWEE", "Námitku může podat jen hodnocený prodejce.");
    if (!"visible".equals(rev.getModerationStatus()))
      throw ApiException.badRequest("REVIEW_NOT_VISIBLE", "Recenze už není veřejně viditelná.");
    if (disputes.findByReviewIdAndStatus(reviewId, ReviewDispute.STATUS_OPEN).isPresent())
      throw ApiException.conflict("DISPUTE_OPEN", "K této recenzi už existuje otevřená námitka.");
    ReviewDispute d = new ReviewDispute();
    d.setReviewId(reviewId);
    d.setDisputerId(me.getId());
    d.setReason(reason);
    d.setStatus(ReviewDispute.STATUS_OPEN);
    d.setCreatedAt(OffsetDateTime.now());
    ReviewDispute saved;
    try {
      saved = txOps.insertDispute(d);
    } catch (org.springframework.dao.DataIntegrityViolationException race) {
      throw ApiException.conflict("DISPUTE_OPEN", "K této recenzi už existuje otevřená námitka.");
    }
    audit.log(me.getId(), "REVIEW_DISPUTE_OPEN", "review", reviewId);
    return saved;
  }

  /** Námitky podané přihlášeným prodejcem (pro jeho profil a seznam hodnocení). */
  @Transactional(readOnly = true)
  public List<DisputeResponse> mine() {
    User me = current.require();
    return disputes.findByDisputerIdOrderByIdDesc(me.getId()).stream().map(this::toResponse).toList();
  }

  /** Otevřená námitka k dané recenzi — pro zobrazení stavu námitky. */
  @Transactional(readOnly = true)
  public DisputeResponse openForReview(Long reviewId) {
    return disputes.findByReviewIdAndStatus(reviewId, ReviewDispute.STATUS_OPEN)
        .map(this::toResponse).orElse(null);
  }

  /** Poslední námitka (kterákoliv stav) — kratší tvar pro API hodnocení. */
  @Transactional(readOnly = true)
  public String statusOf(Long reviewId) {
    List<ReviewDispute> rows = disputes.findLatestForReview(reviewId);
    return rows.isEmpty() ? null : rows.get(0).getStatus();
  }

  @Transactional(readOnly = true)
  public List<DisputeResponse> queue(int limit) {
    int n = Math.min(Math.max(limit, 1), 50);
    return disputes.findByStatusOrderByIdAsc(ReviewDispute.STATUS_OPEN,
            org.springframework.data.domain.PageRequest.of(0, n)).stream()
        .map(this::toResponse).toList();
  }

  @Transactional(readOnly = true)
  public long openCount() {
    return disputes.countByStatus(ReviewDispute.STATUS_OPEN);
  }

  /**
   * Rozhodnutí administrátora. `uphold` = námitka oprávněná → recenze se odstraní
   * z veřejného zobrazení a nepočítá se do hodnocení; `reject` = námitka zamítnuta,
   * recenze zůstává v platnosti.
   */
  @Transactional
  public ReviewDispute resolve(Long id, boolean uphold, String note) {
    User admin = current.require();
    ReviewDispute d = disputes.findById(id)
        .orElseThrow(() -> ApiException.notFound("DISPUTE_NOT_FOUND", "Námitka nenalezena."));
    if (!ReviewDispute.STATUS_OPEN.equals(d.getStatus()))
      throw ApiException.conflict("DISPUTE_RESOLVED", "Námitka už byla rozhodnuta.");
    d.setStatus(uphold ? ReviewDispute.STATUS_UPHELD : ReviewDispute.STATUS_REJECTED);
    d.setResolutionNote(note);
    d.setResolvedBy(admin.getId());
    d.setResolvedAt(OffsetDateTime.now());
    if (uphold) {
      reviews.findById(d.getReviewId()).ifPresent(r -> {
        r.setModerationStatus("removed");
        reviews.save(r);
      });
    }
    ReviewDispute saved = disputes.save(d);
    audit.log(admin.getId(), uphold ? "REVIEW_DISPUTE_UPHELD" : "REVIEW_DISPUTE_REJECTED",
        "review", d.getReviewId());
    return saved;
  }

  public DisputeResponse toResponse(ReviewDispute d) {
    return new DisputeResponse(d.getId(), d.getReviewId(), d.getDisputerId(), d.getReason(),
        d.getStatus(), d.getResolutionNote(), d.getCreatedAt(), d.getResolvedAt());
  }
}