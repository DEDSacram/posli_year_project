package cz.bazar.service;

import cz.bazar.domain.Conversation;
import cz.bazar.domain.Favorite;
import cz.bazar.domain.Notification;
import cz.bazar.domain.Review;
import cz.bazar.domain.ReviewDispute;
import cz.bazar.repository.ConversationRepository;
import cz.bazar.repository.FavoriteRepository;
import cz.bazar.repository.NotificationRepository;
import cz.bazar.repository.ReviewDisputeRepository;
import cz.bazar.repository.ReviewRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Vkládání řádků chráněných unikátními indexy ve vlastní transakci.
 *
 * Check-then-insert kontrola v servisní vrstvě je vůči souběžným požadavkům
 * závodivá; unikátní index je autoritativní pojistka. Vložení v REQUIRES_NEW
 * transakci způsobí, že porušení indexu (DataIntegrityViolationException při
 * flush) nezničí okolní transakci volajícího — ten může porážku závodu přeložit
 * na sémantickou odpověď (idempotentní návrat existujícího řádku / 409) místo
 * obecného CONFLICT a případného rollbacku okolní práce (typicky aktualizace ceny).
 */
@Component
@RequiredArgsConstructor
public class IntegrityTxOps {
  private final FavoriteRepository favorites;
  private final ReviewRepository reviews;
  private final ReviewDisputeRepository disputes;
  private final NotificationRepository notifications;
  private final ConversationRepository conversations;

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public Favorite insertFavorite(Favorite favorite) {
    return favorites.saveAndFlush(favorite);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public Review insertReview(Review review) {
    return reviews.saveAndFlush(review);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public ReviewDispute insertDispute(ReviewDispute dispute) {
    return disputes.saveAndFlush(dispute);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public Notification insertNotification(Notification notification) {
    return notifications.saveAndFlush(notification);
  }

  @Transactional(propagation = Propagation.REQUIRES_NEW)
  public Conversation insertConversation(Conversation conversation) {
    return conversations.saveAndFlush(conversation);
  }
}
