package cz.bazar.controller;

import cz.bazar.dto.CommonDtos.Page;
import cz.bazar.dto.UserDtos.MarkAllReadResponse;
import cz.bazar.dto.UserDtos.MarkReadResponse;
import cz.bazar.dto.UserDtos.NotificationResponse;
import cz.bazar.dto.UserDtos.UnreadCountResponse;
import cz.bazar.service.NotificationService;
import org.springframework.web.bind.annotation.*;

/** Upozornění v profilu — zlevnění inzerátů uložených do oblíbených. */
@RestController
@RequestMapping("/notifications")
public class NotificationController {
  private final NotificationService notifications;

  public NotificationController(NotificationService notifications) {
    this.notifications = notifications;
  }

  @GetMapping
  public Page<NotificationResponse> list(@RequestParam(required = false) Long cursor,
                                         @RequestParam(defaultValue = "20") int limit) {
    return notifications.mine(cursor, limit);
  }

  @GetMapping("/unread-count")
  public UnreadCountResponse unreadCount() {
    return notifications.unreadCount();
  }

  @PostMapping("/{id}/read")
  public MarkReadResponse markRead(@PathVariable Long id) {
    return notifications.markRead(id);
  }

  @PostMapping("/read-all")
  public MarkAllReadResponse markAllRead() {
    return notifications.markAllRead();
  }
}
