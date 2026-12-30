package cz.bazar.realtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import cz.bazar.domain.User;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.JwtService;
import cz.bazar.security.TokenRevocationStore;
import io.jsonwebtoken.Claims;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * Revalidace živých WebSocket relací proti revokačnímu store: odhlášení,
 * změna hesla, blokace či mazání účtu musí spoj ukončit, výpadek Redisu
 * ale nesmí spustit hromadné zavírání.
 */
class RealtimeHubTest {

  private static final long USER_ID = 42L;
  private static final String SID = "family-1";
  private static final long VERSION = 7L;

  private JwtService jwt;
  private TokenRevocationStore revocations;
  private UserRepository users;
  private RealtimeHub hub;
  private WebSocketSession session;
  private Claims claims;

  @BeforeEach
  void setUp() {
    jwt = mock(JwtService.class);
    revocations = mock(TokenRevocationStore.class);
    users = mock(UserRepository.class);
    hub = new RealtimeHub(new ObjectMapper(), jwt, revocations, users);

    claims = mock(Claims.class);
    when(claims.get(JwtService.CLAIM_TYPE, String.class)).thenReturn(JwtService.TYPE_ACCESS);
    when(claims.get(JwtService.CLAIM_SID, String.class)).thenReturn(SID);
    when(claims.get(JwtService.CLAIM_VERSION)).thenReturn(VERSION);
    when(claims.getSubject()).thenReturn(String.valueOf(USER_ID));
    when(jwt.parse("tok")).thenReturn(claims);

    User user = mock(User.class);
    when(users.findById(USER_ID)).thenReturn(Optional.of(user));
    when(revocations.checkAccess(USER_ID, SID, VERSION)).thenReturn(TokenRevocationStore.AccessCheck.OK);

    session = mock(WebSocketSession.class);
    when(session.getId()).thenReturn("session-1");
    when(session.isOpen()).thenReturn(true);
  }

  private void authenticate() throws Exception {
    hub.afterConnectionEstablished(session);
    hub.handleTextMessage(session, new TextMessage("{\"type\":\"auth\",\"token\":\"tok\"}"));
  }

  private List<String> sentMessages() throws Exception {
    ArgumentCaptor<TextMessage> captor = ArgumentCaptor.forClass(TextMessage.class);
    verify(session, atLeastOnce()).sendMessage(captor.capture());
    return captor.getAllValues().stream().map(TextMessage::getPayload).toList();
  }

  @Test
  void authOkOdesleReadyAZapisujeRelaci() throws Exception {
    authenticate();

    assertThat(sentMessages()).anySatisfy(m ->
        assertThat(m).contains("\"type\":\"ready\"").contains("\"userId\":42"));
    verify(session, never()).close(any(CloseStatus.class));
  }

  @Test
  void neplatnyTokenUzavreSpojeni() throws Exception {
    when(revocations.checkAccess(USER_ID, SID, VERSION))
        .thenReturn(TokenRevocationStore.AccessCheck.SESSION_REVOKED);

    hub.afterConnectionEstablished(session);
    hub.handleTextMessage(session, new TextMessage("{\"type\":\"auth\",\"token\":\"tok\"}"));

    assertThat(sentMessages()).anyMatch(m -> m.contains("\"type\":\"auth_error\""));
    verify(session).close(CloseStatus.POLICY_VIOLATION);
    // Relace se do byUser nezapsala — sendToUser nesmí nic doručit.
    hub.sendToUser(USER_ID, "chat_message", null);
    verify(session, times(1)).sendMessage(any(TextMessage.class));
  }

  @Test
  void sweepPriRevokaciUzavreZivouRelaci() throws Exception {
    authenticate();
    when(revocations.checkAccess(USER_ID, SID, VERSION))
        .thenReturn(TokenRevocationStore.AccessCheck.SESSION_REVOKED);

    hub.revalidateSessions();

    assertThat(sentMessages()).anySatisfy(m ->
        assertThat(m).contains("\"type\":\"auth_error\"").contains("SESSION_REVOKED"));
    verify(session).close(CloseStatus.POLICY_VIOLATION);
    // Po zavření hub už zprávy tomuto uživateli nedoručuje.
    clearInvocations(session);
    hub.sendToUser(USER_ID, "chat_message", null);
    verify(session, never()).sendMessage(any(TextMessage.class));
  }

  @Test
  void sweepPriOdblokovaniNechaRelaciZit() throws Exception {
    authenticate();

    hub.revalidateSessions();

    verify(session, never()).close(any(CloseStatus.class));
    // Relace dál přijímá zprávy.
    hub.sendToUser(USER_ID, "chat_message", null);
    verify(session, atLeastOnce()).sendMessage(any(TextMessage.class));
  }

  @Test
  void sweepPriPadajiciRedisChranIRelaci() throws Exception {
    authenticate();
    when(revocations.checkAccess(USER_ID, SID, VERSION))
        .thenThrow(new IllegalStateException("Redis nedostupný"));

    hub.revalidateSessions();

    verify(session, never()).close(any(CloseStatus.class));
    hub.sendToUser(USER_ID, "chat_message", null);
    verify(session, atLeastOnce()).sendMessage(any(TextMessage.class));
  }

  @Test
  void uzavriSpojeniUvolniRegistraci() throws Exception {
    authenticate();

    hub.afterConnectionClosed(session, CloseStatus.NORMAL);

    hub.sendToUser(USER_ID, "chat_message", null);
    verify(session, times(1)).sendMessage(any(TextMessage.class)); // jen "ready"
  }
}
