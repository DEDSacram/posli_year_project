package cz.bazar.service;

import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.AuthPrincipal;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

import java.time.OffsetDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** ID se bere z ověřeného tokenu bez DB; require() načítá entitu jen pro obchodní logiku. */
class CurrentUserServiceTest {

  private UserRepository users;
  private CurrentUserService current;

  @BeforeEach
  void setUp() {
    users = mock(UserRepository.class);
    current = new CurrentUserService(users);
    SecurityContextHolder.getContext().setAuthentication(
        new UsernamePasswordAuthenticationToken(new AuthPrincipal(3L, "sid-1", 0L, false), null));
  }

  @AfterEach
  void tearDown() {
    SecurityContextHolder.clearContext();
  }

  private User user() {
    User u = new User();
    u.setId(3L);
    u.setEmail("a@b.cz");
    return u;
  }

  @Test
  void id_a_optional_id_nesahaji_do_db() {
    assertThat(current.requireId()).isEqualTo(3L);
    assertThat(current.currentUserId()).isEqualTo(3L);
    assertThat(current.optionalId()).isEqualTo(3L);
    verify(users, never()).findById(org.mockito.ArgumentMatchers.any());
    verify(users, never()).findByEmailIgnoreCase(org.mockito.ArgumentMatchers.any());
  }

  @Test
  void require_nacte_entitu_podle_id() {
    when(users.findById(3L)).thenReturn(Optional.of(user()));
    assertThat(current.require().getId()).isEqualTo(3L);
    verify(users).findById(3L);
  }

  @Test
  void blokovany_uzivatel_ma_403() {
    User u = user();
    u.setBlockedAt(OffsetDateTime.now());
    when(users.findById(3L)).thenReturn(Optional.of(u));
    assertThatThrownBy(() -> current.require())
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("ACCOUNT_BLOCKED"));
  }

  @Test
  void smazany_uzivatel_ma_401() {
    User u = user();
    u.setDeletedAt(OffsetDateTime.now());
    when(users.findById(3L)).thenReturn(Optional.of(u));
    assertThatThrownBy(() -> current.require())
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("ACCOUNT_DELETED"));
  }
}
