package cz.bazar.controller;

import cz.bazar.dto.ChatDtos.ConversationCreateRequest;
import cz.bazar.dto.ChatDtos.ConversationCreatedResponse;
import cz.bazar.dto.ChatDtos.ConversationDetailResponse;
import cz.bazar.dto.ChatDtos.ConversationPollResponse;
import cz.bazar.dto.ChatDtos.ConversationResponse;
import cz.bazar.dto.ChatDtos.InterestResponse;
import cz.bazar.dto.ChatDtos.MessageCreateRequest;
import cz.bazar.dto.ChatDtos.MessageResponse;
import cz.bazar.dto.CommonDtos.Page;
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
  public ResponseEntity<ConversationCreatedResponse> create(@Valid @RequestBody ConversationCreateRequest r) {
    var c = chat.getOrCreate(r.listingId());
    return ResponseEntity.status(201).body(new ConversationCreatedResponse(
        c.getId(), c.getListingId(), c.getBuyerId(), c.getSellerId()));
  }

  @GetMapping("/conversations")
  public Map<String, Object> list() {
    List<ConversationResponse> data = chat.myConversations();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", data);
    out.put("nextCursor", null);
    return out;
  }

  /** Souhrn konverzací vč. poslední zprávy — pro efektivní polling klienta. */
  @GetMapping("/conversations/summary")
  public Map<String, Object> summary() {
    List<ConversationPollResponse> data = chat.myConversationSummaries();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("data", data);
    return out;
  }

  /** Detail konverzace (protistrana, aktuální cena inzerátu, stav rezervace/obchodu). */
  @GetMapping("/conversations/{id}")
  public ConversationDetailResponse detail(@PathVariable Long id) {
    return chat.conversationDetail(id);
  }

  @PostMapping("/messages")
  public ResponseEntity<MessageResponse> send(@Valid @RequestBody MessageCreateRequest r) {
    var m = chat.send(r);
    return ResponseEntity.status(201).body(ChatService.messageResponse(m));
  }

  /** Prodejce přijme cenovou nabídku: změní cenu inzerátu a rezervuje ho kupci. */
  @PostMapping("/conversations/{id}/offers/{messageId}/accept")
  public ConversationDetailResponse acceptOffer(@PathVariable Long id, @PathVariable Long messageId) {
    return chat.acceptOffer(id, messageId);
  }

  /** Prodejce zamítne cenovou nabídku bez změny ceny a rezervace. */
  @PostMapping("/conversations/{id}/offers/{messageId}/reject")
  public ConversationDetailResponse rejectOffer(@PathVariable Long id, @PathVariable Long messageId) {
    return chat.rejectOffer(id, messageId);
  }

  /** Prodejce přiřadí rezervaci vybranému kupci (bez změny ceny). */
  @PostMapping("/conversations/{id}/reserve")
  public ConversationDetailResponse reserveForBuyer(@PathVariable Long id) {
    return chat.reserveForBuyer(id);
  }

  @GetMapping("/conversations/{id}/messages")
  public Page<MessageResponse> history(@PathVariable Long id,
      @RequestParam(required = false) Long cursor, @RequestParam(defaultValue = "20") int limit) {
    return chat.history(id, cursor, limit);
  }

  @GetMapping("/interest")
  public InterestResponse interest(@RequestParam Long listingId) {
    return chat.interest(listingId);
  }
}
