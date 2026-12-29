package cz.bazar.controller;

import cz.bazar.dto.Dtos.*;
import cz.bazar.service.ChatService;
import jakarta.validation.Valid;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/chat")
public class ChatController {
  private final ChatService chat;
  public ChatController(ChatService chat) { this.chat = chat; }

  @PostMapping("/conversations")
  public ResponseEntity<Map<String, Object>> create(@Valid @RequestBody ConversationCreate r) {
    var c = chat.getOrCreate(r.listingId());
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", c.getId());
    m.put("listingId", c.getListingId());
    m.put("buyerId", c.getBuyerId());
    m.put("sellerId", c.getSellerId());
    return ResponseEntity.status(201).body(m);
  }

  @GetMapping("/conversations")
  public Map<String, Object> list() {
    List<Map<String, Object>> data = chat.myConversations();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", data);
    out.put("nextCursor", null);
    return out;
  }

  /** Souhrn konverzací vč. poslední zprávy — pro efektivní polling klienta. */
  @GetMapping("/conversations/summary")
  public Map<String, Object> summary() {
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", chat.myConversationSummaries());
    return out;
  }

  /** Detail konverzace (protistrana, aktuální cena inzerátu, stav rezervace/obchodu). */
  @GetMapping("/conversations/{id}")
  public Map<String, Object> detail(@PathVariable Long id) {
    return chat.conversationDetail(id);
  }

  @PostMapping("/messages")
  public ResponseEntity<Map<String, Object>> send(@Valid @RequestBody MessageCreate r) {
    var m = chat.send(r);
    return ResponseEntity.status(201).body(ChatService.messageToMap(m));
  }

  /** Prodejce přijme cenovou nabídku: změní cenu inzerátu a rezervuje ho kupci. */
  @PostMapping("/conversations/{id}/offers/{messageId}/accept")
  public Map<String, Object> acceptOffer(@PathVariable Long id, @PathVariable Long messageId) {
    return chat.acceptOffer(id, messageId);
  }

  /** Prodejce zamítne cenovou nabídku bez změny ceny a rezervace. */
  @PostMapping("/conversations/{id}/offers/{messageId}/reject")
  public Map<String, Object> rejectOffer(@PathVariable Long id, @PathVariable Long messageId) {
    return chat.rejectOffer(id, messageId);
  }

  /** Prodejce přiřadí rezervaci vybranému kupci (bez změny ceny). */
  @PostMapping("/conversations/{id}/reserve")
  public Map<String, Object> reserveForBuyer(@PathVariable Long id) {
    return chat.reserveForBuyer(id);
  }

  @GetMapping("/conversations/{id}/messages")
  public Page<Map<String, Object>> history(@PathVariable Long id,
      @RequestParam(required = false) Long cursor, @RequestParam(defaultValue = "20") int limit) {
    return chat.history(id, cursor, limit);
  }

  @GetMapping("/interest")
  public Map<String, Object> interest(@RequestParam Long listingId) {
    return chat.interest(listingId);
  }
}
