package cz.bazar.service;

import cz.bazar.domain.Favorite;
import cz.bazar.domain.Listing;
import cz.bazar.domain.Notification;
import cz.bazar.domain.User;
import cz.bazar.dto.CommonDtos.Page;
import cz.bazar.dto.UserDtos.MarkAllReadResponse;
import cz.bazar.dto.UserDtos.MarkReadResponse;
import cz.bazar.dto.UserDtos.NotificationResponse;
import cz.bazar.dto.UserDtos.UnreadCountResponse;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.FavoriteRepository;
import cz.bazar.repository.NotificationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * Upozornění v profilu — dnes pouze zlevnění inzerátu, který uživatel
 * uložil do oblíbených (zadání: „Upozornění na zlevnění“).
 * Upozornění vzniká při reálné změně ceny, deduplikuje se na (uživatel, inzerát, cena).
 */
@Service
@RequiredArgsConstructor
public class NotificationService {
  private static final int MAX_LIMIT = 50;

  private final NotificationRepository notifications;
  private final FavoriteRepository favorites;
  private final CurrentUserService current;
  private final IntegrityTxOps txOps;
  private final RealtimeService realtime;

  @Transactional(readOnly = true)
  public Page<NotificationResponse> mine(Long cursor, int limit) {
    User me = current.require();
    limit = Math.min(Math.max(limit, 1), MAX_LIMIT);
    List<Notification> rows = cursor == null
        ? notifications.findByUserIdOrderByIdDesc(me.getId(), PageRequest.of(0, limit + 1))
        : notifications.findByUserIdAndIdLessThanOrderByIdDesc(me.getId(), cursor, PageRequest.of(0, limit + 1));
    String next = null;
    List<Notification> page = rows;
    if (rows.size() > limit) {
      page = rows.subList(0, limit);
      next = String.valueOf(page.get(page.size() - 1).getId());
    }
    return new Page<>(page.stream().map(this::toResponse).toList(), next);
  }

  @Transactional(readOnly = true)
  public UnreadCountResponse unreadCount() {
    User me = current.require();
    return new UnreadCountResponse(notifications.countByUserIdAndReadAtIsNull(me.getId()));
  }

  @Transactional
  public MarkReadResponse markRead(Long id) {
    User me = current.require();
    // Dotaz je scoped na vlastníka; 0 aktualizovaných řádků = neexistuje nebo cizí
    // (jednotná 404, aby nešlo sondovat cizí ID).
    int updated = notifications.markRead(id, me.getId(), OffsetDateTime.now());
    if (updated == 0 && !notifications.existsByIdAndUserId(id, me.getId())) {
      throw ApiException.notFound("NOTIFICATION_NOT_FOUND", "Upozornění nenalezeno.");
    }
    return new MarkReadResponse(id, true);
  }

  @Transactional
  public MarkAllReadResponse markAllRead() {
    User me = current.require();
    int changed = notifications.markAllRead(me.getId(), OffsetDateTime.now());
    return new MarkAllReadResponse(changed);
  }

  /**
   * Vyvolá se po uložení inzerátu, jehož cena klesla. Rozešle upozornění všem,
   * kdo má inzerát v oblíbených (mimo samotného prodejce); duplikáty přeskočí.
   *
   * @return počet vytvořených upozornění
   */
  @Transactional
  public int notifyPriceDrop(Listing listing, BigDecimal oldPrice, BigDecimal newPrice) {
    if (newPrice.compareTo(oldPrice) >= 0) return 0;
    OffsetDateTime now = OffsetDateTime.now();
    String title = "Zlevnění: " + listing.getTitle();
    int created = 0;
    List<Favorite> targets = favorites.findByListingId(listing.getId());
    for (Favorite f : targets) {
      if (listing.getSellerId().equals(f.getUserId())) continue; // prodejce se sám neupozorňuje
      if (f.getUserId() == null) continue;
      if (!notifications.findUnreadByTarget(f.getUserId(), listing.getId(),
          Notification.TYPE_PRICE_DROP, newPrice).isEmpty()) {
        continue; // stejné zlevnění už visí nepřečtené
      }
      Notification n = new Notification();
      n.setUserId(f.getUserId());
      n.setType(Notification.TYPE_PRICE_DROP);
      n.setListingId(listing.getId());
      n.setTitle(title);
      n.setOldPriceCzk(oldPrice);
      n.setNewPriceCzk(newPrice);
      n.setCreatedAt(now);
      try {
        Notification saved = txOps.insertNotification(n);
        created++;
        realtime.sendToUserAfterCommit(f.getUserId(), "notification",
            Map.of("notification", toResponse(saved)));
      } catch (org.springframework.dao.DataIntegrityViolationException duplicate) {
        // Souběžné zlevnění už upozornění vytvořilo — přeskočit, cenu nerollbackovat.
      }
    }
    return created;
  }

  public NotificationResponse toResponse(Notification n) {
    return new NotificationResponse(n.getId(), n.getType(), n.getListingId(), n.getTitle(),
        n.getOldPriceCzk(), n.getNewPriceCzk(), n.isRead(), n.getCreatedAt());
  }
}