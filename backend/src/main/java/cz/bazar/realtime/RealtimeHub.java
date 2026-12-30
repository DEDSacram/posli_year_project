package cz.bazar.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.JwtService;
import cz.bazar.security.TokenRevocationStore;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.TextWebSocketHandler;

import java.util.*;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;

/**
 * WebSocket hub pro živé doručování událostí (zprávy v chatu, upozornění,
 * změny konverzace). Klient se po připojení ověří první zprávou
 * {@code {"type":"auth","token":"<access token>"}} — access token tak neputuje
 * v URL ani v logách. Neověřené spojení se po krátkém timeoutu zavře.
 * Živé relace se periodicky revalidují proti revokačnímu store (viz
 * {@link #revalidateSessions()}), takže odhlášení či blokace účtu spojení ukončí.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class RealtimeHub extends TextWebSocketHandler {
  private static final long AUTH_TIMEOUT_SECONDS = 10;

  private final ObjectMapper mapper;
  private final JwtService jwt;
  private final TokenRevocationStore revocations;
  private final UserRepository users;

  /** Ověřená relace: kromě identifikace uživatele drží i sid/verzi z tokenu pro sweep revokací. */
  private record SessionAuth(WebSocketSession session, long userId, String sid, long version) {}

  private final Map<String, WebSocketSession> pending = new ConcurrentHashMap<>();
  private final Map<String, SessionAuth> sessionUsers = new ConcurrentHashMap<>();
  private final Map<Long, Set<WebSocketSession>> byUser = new ConcurrentHashMap<>();

  @Override
  public void afterConnectionEstablished(WebSocketSession session) {
    pending.put(session.getId(), session);
    CompletableFuture.delayedExecutor(AUTH_TIMEOUT_SECONDS, TimeUnit.SECONDS).execute(() -> {
      if (pending.containsKey(session.getId())) {
        pending.remove(session.getId());
        closeQuietly(session, CloseStatus.POLICY_VIOLATION);
      }
    });
  }

  @Override
  protected void handleTextMessage(WebSocketSession session, TextMessage message) {
    JsonNode node;
    try {
      node = mapper.readTree(message.getPayload());
    } catch (Exception e) {
      closeQuietly(session, CloseStatus.BAD_DATA);
      return;
    }
    String type = node.path("type").asText("");
    if ("ping".equals(type)) {
      sendRaw(session, Map.of("type", "pong"));
      return;
    }
    if (!"auth".equals(type)) return;
    SessionAuth auth = verifyToken(node.path("token").asText(""), session);
    if (auth == null) {
      sendRaw(session, Map.of("type", "auth_error"));
      closeQuietly(session, CloseStatus.POLICY_VIOLATION);
      return;
    }
    pending.remove(session.getId());
    SessionAuth previous = sessionUsers.put(session.getId(), auth);
    if (previous != null) removeFromUser(previous.userId(), session);
    byUser.computeIfAbsent(auth.userId(), k -> ConcurrentHashMap.newKeySet()).add(session);
    sendRaw(session, Map.of("type", "ready", "userId", auth.userId()));
  }

  private SessionAuth verifyToken(String token, WebSocketSession session) {
    if (token == null || token.isBlank()) return null;
    try {
      Claims claims = jwt.parse(token);
      if (!JwtService.TYPE_ACCESS.equals(claims.get(JwtService.CLAIM_TYPE, String.class))) return null;
      String subject = claims.getSubject();
      String sid = claims.get(JwtService.CLAIM_SID, String.class);
      Long ver = JwtService.longClaim(claims, JwtService.CLAIM_VERSION);
      if (subject == null || sid == null || sid.isBlank() || ver == null) return null;
      long userId = Long.parseLong(subject);
      TokenRevocationStore.AccessCheck check = revocations.checkAccess(userId, sid, ver);
      if (check != TokenRevocationStore.AccessCheck.OK) return null;
      var user = users.findById(userId).orElse(null);
      if (user == null || user.getDeletedAt() != null || user.isBlocked()) return null;
      return new SessionAuth(session, userId, sid, ver);
    } catch (Exception e) {
      return null;
    }
  }

  @Override
  public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
    pending.remove(session.getId());
    SessionAuth auth = sessionUsers.remove(session.getId());
    if (auth != null) removeFromUser(auth.userId(), session);
  }

  /**
   * Periodicky ověří, že relace po autentizaci stále platí — logout (revokace
   * rodiny), změna hesla (nová auth verze) i blokace/mazání účtu se propíší do
   * revokačního store a hub je díky tomu zavře, místo aby neověřený klient nadále
   * dostával chat a notifikace. Klient se po zavření reconnectne sám.
   */
  public void revalidateSessions() {
    for (SessionAuth auth : sessionUsers.values()) {
      WebSocketSession session = auth.session();
      try {
        TokenRevocationStore.AccessCheck check =
            revocations.checkAccess(auth.userId(), auth.sid(), auth.version());
        if (check == TokenRevocationStore.AccessCheck.OK) continue;
        log.info("WebSocket relace {} ztratila platnost ({}) — zavíram", session.getId(), check);
        sendRaw(session, Map.of("type", "auth_error", "reason", String.valueOf(check)));
        sessionUsers.remove(session.getId());
        removeFromUser(auth.userId(), session);
        closeQuietly(session, CloseStatus.POLICY_VIOLATION);
      } catch (Exception e) {
        // Padající Redis nesmí spustit hromadné zavírání — při dalším sweepu se zkusí znovu.
        log.warn("Revalidaci WebSocket relace {} se nepodarilo provest", session.getId(), e);
      }
    }
  }

  private void removeFromUser(Long userId, WebSocketSession session) {
    Set<WebSocketSession> set = byUser.get(userId);
    if (set == null) return;
    set.remove(session);
    if (set.isEmpty()) byUser.remove(userId);
  }

  public void sendToUser(Long userId, String type, Map<String, Object> payload) {
    if (userId != null) sendToUsers(List.of(userId), type, payload);
  }

  public void sendToUsers(Collection<Long> userIds, String type, Map<String, Object> payload) {
    if (userIds == null || userIds.isEmpty()) return;
    Map<String, Object> msg = new LinkedHashMap<>();
    msg.put("type", type);
    if (payload != null) msg.putAll(payload);
    String json;
    try {
      json = mapper.writeValueAsString(msg);
    } catch (Exception e) {
      log.warn("Nepodařilo se serializovat WebSocket událost {}", type, e);
      return;
    }
    Set<WebSocketSession> targets = new LinkedHashSet<>();
    for (Long userId : userIds) {
      Set<WebSocketSession> set = byUser.get(userId);
      if (set != null) targets.addAll(set);
    }
    for (WebSocketSession session : targets) {
      sendJson(session, json);
    }
  }

  private void sendRaw(WebSocketSession session, Map<String, Object> msg) {
    try {
      sendJson(session, mapper.writeValueAsString(msg));
    } catch (Exception e) {
      log.debug("WebSocket zprávu se nepodařilo odeslat", e);
    }
  }

  private void sendJson(WebSocketSession session, String json) {
    if (!session.isOpen()) return;
    try {
      synchronized (session) {
        if (session.isOpen()) session.sendMessage(new TextMessage(json));
      }
    } catch (Exception e) {
      log.debug("WebSocket session {} není dostupná: {}", session.getId(), e.toString());
      closeQuietly(session, CloseStatus.SESSION_NOT_RELIABLE);
    }
  }

  private void closeQuietly(WebSocketSession session, CloseStatus status) {
    try {
      if (session.isOpen()) session.close(status);
    } catch (Exception ignored) {
      // spojení už může být zavřené
    }
  }
}
