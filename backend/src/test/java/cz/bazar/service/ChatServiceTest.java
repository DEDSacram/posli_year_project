package cz.bazar.service;

import cz.bazar.domain.ChatMessage;
import cz.bazar.domain.Conversation;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.ChatMessageRepository;
import cz.bazar.repository.ConversationRepository;
import cz.bazar.repository.ListingRepository;
import cz.bazar.repository.ReservationRepository;
import cz.bazar.repository.SaleTransactionRepository;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.RateLimitProperties;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import cz.bazar.dto.ChatDtos;

import java.math.BigDecimal;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/** Odmítnutí cenové nabídky prodejcem v chatu. */
class ChatServiceTest {

  private ConversationRepository conversations;
  private ChatMessageRepository messages;
  private ListingRepository listings;
  private CurrentUserService current;
  private ListingService listingService;
  private ReservationService reservationService;
  private SaleTransactionRepository transactions;
  private ReservationRepository reservations;
  private RealtimeService realtime;
  private ChatService service;

  @BeforeEach
  void setUp() {
    conversations = mock(ConversationRepository.class);
    messages = mock(ChatMessageRepository.class);
    listings = mock(ListingRepository.class);
    current = mock(CurrentUserService.class);
    listingService = mock(ListingService.class);
    reservationService = mock(ReservationService.class);
    transactions = mock(SaleTransactionRepository.class);
    reservations = mock(ReservationRepository.class);
    realtime = mock(RealtimeService.class);
    service = spy(new ChatService(
        conversations,
        messages,
        listings,
        current,
        mock(ApiRateLimiter.class),
        new RateLimitProperties(),
        mock(IntegrityTxOps.class),
        mock(UserRepository.class),
        listingService,
        reservationService,
        transactions,
        reservations,
        realtime));
    when(current.require()).thenReturn(user(2L));
    when(conversations.findById(33L)).thenReturn(Optional.of(conversation()));
    when(messages.save(any(ChatMessage.class))).thenAnswer(inv -> {
      ChatMessage m = inv.getArgument(0);
      if (m.getId() == null) m.setId(99L);
      return m;
    });
    doReturn(new ChatDtos.ConversationDetailResponse(
        33L, 7L, 1L, 2L, null, "seller", null, null, null, null, null, null, null))
        .when(service).conversationDetail(33L);
  }

  private static User user(Long id) {
    User u = new User();
    u.setId(id);
    u.setDisplayName("U" + id);
    return u;
  }

  private static Conversation conversation() {
    Conversation c = new Conversation();
    c.setId(33L);
    c.setListingId(7L);
    c.setBuyerId(1L);
    c.setSellerId(2L);
    return c;
  }

  private static ChatMessage offer(String status) {
    ChatMessage m = new ChatMessage();
    m.setId(44L);
    m.setConversationId(33L);
    m.setSenderId(1L);
    m.setKind(ChatMessage.KIND_OFFER);
    m.setOfferPriceCzk(new BigDecimal("1500.00"));
    m.setOfferStatus(status);
    m.setBodyText("Nabídka ceny: 1 500 Kč");
    return m;
  }

  @Test
  void sellerRejectsPendingOfferWithoutChangingPriceOrReservation() {
    ChatMessage offer = offer(ChatMessage.OFFER_PENDING);
    when(messages.findById(44L)).thenReturn(Optional.of(offer));

    ChatDtos.ConversationDetailResponse out = service.rejectOffer(33L, 44L);

    assertThat(offer.getOfferStatus()).isEqualTo(ChatMessage.OFFER_REJECTED);
    assertThat(out.rejectedMessageId()).isEqualTo(44L);
    ArgumentCaptor<ChatMessage> saved = ArgumentCaptor.forClass(ChatMessage.class);
    verify(messages, times(2)).save(saved.capture());
    assertThat(saved.getAllValues()).anySatisfy(m -> {
      assertThat(m.getKind()).isEqualTo(ChatMessage.KIND_SYSTEM);
      assertThat(m.getBodyText())
          .contains("Zamítnuta nabídka")
          .contains(PriceRules.display(new BigDecimal("1500.00")));
    });
    verify(realtime).sendToUsersAfterCommit(eq(java.util.List.of(1L, 2L)), eq("chat_message"), any());
    verify(realtime).sendToUsersAfterCommit(eq(java.util.List.of(1L, 2L)), eq("conversation_changed"), any());
    verifyNoInteractions(listings, listingService, reservationService, transactions, reservations);
  }

  @Test
  void buyerCannotRejectOffer() {
    when(current.require()).thenReturn(user(1L));

    assertThatThrownBy(() -> service.rejectOffer(33L, 44L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("ONLY_SELLER"));
    verify(messages, never()).save(any());
    verifyNoInteractions(realtime);
  }

  @Test
  void alreadyResolvedOfferCannotBeRejectedAgain() {
    when(messages.findById(44L)).thenReturn(Optional.of(offer(ChatMessage.OFFER_ACCEPTED)));

    assertThatThrownBy(() -> service.rejectOffer(33L, 44L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("OFFER_ALREADY_RESOLVED"));
    verify(messages, never()).save(any());
  }

  @Test
  void nonOfferMessageAndForeignMessageAreRejected() {
    ChatMessage plain = offer(null);
    plain.setKind(ChatMessage.KIND_USER);
    when(messages.findById(44L)).thenReturn(Optional.of(plain));
    assertThatThrownBy(() -> service.rejectOffer(33L, 44L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("NOT_AN_OFFER"));

    ChatMessage foreign = offer(ChatMessage.OFFER_PENDING);
    foreign.setConversationId(34L);
    when(messages.findById(44L)).thenReturn(Optional.of(foreign));
    assertThatThrownBy(() -> service.rejectOffer(33L, 44L))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("MESSAGE_MISMATCH"));
  }
}
