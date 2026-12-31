package cz.bazar.service;

import cz.bazar.domain.User;
import cz.bazar.dto.AuthDtos.ChangePasswordRequest;
import cz.bazar.dto.AuthDtos.LoginRequest;
import cz.bazar.dto.AuthDtos.RegisterRequest;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.LoginRateLimiter;
import cz.bazar.security.RateLimitProperties;
import cz.bazar.security.TokenRevocationStore;
import cz.bazar.service.RefreshTokenTxOps.IssuedTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Registrace nikdy nepřiděluje role; login používá blind index; změna hesla odvolá session. */
class AuthServiceTest {
  private UserRepository users;
  private PasswordEncoder encoder;
  private RefreshTokenService refreshTokens;
  private RefreshTokenTxOps txOps;
  private TokenRevocationStore revocations;
  private EmailCryptoService emails;
  private AuthService auth;

  @BeforeEach
  void setUp() {
    users = mock(UserRepository.class);
    encoder = mock(PasswordEncoder.class);
    refreshTokens = mock(RefreshTokenService.class);
    txOps = mock(RefreshTokenTxOps.class);
    revocations = mock(TokenRevocationStore.class);
    emails = mock(EmailCryptoService.class);
    auth = new AuthService(users, encoder, refreshTokens, txOps, revocations,
        mock(LoginRateLimiter.class), mock(ApiRateLimiter.class), new RateLimitProperties(), emails);
    when(emails.encrypt(any())).thenReturn(new EmailCryptoService.EncryptedEmail(
        new byte[]{1, 2}, new byte[]{3, 4}, 1));
    when(emails.blindCandidates(any())).thenReturn(List.of(new byte[]{3, 4}));
    when(users.existsByEmailBidx(any())).thenReturn(false);
    when(users.save(any())).thenAnswer(i -> i.getArgument(0));
    when(encoder.encode(any())).thenReturn("hash");
    when(refreshTokens.issue(any())).thenAnswer(i -> {
      User u = i.getArgument(0);
      return new IssuedTokens(u.getRoles().contains("ADMIN") ? "admin-token" : "user-token", "refresh-token");
    });
  }

  private User savedUser() {
    ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
    verify(users, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
    return captor.getAllValues().get(captor.getAllValues().size() - 1);
  }

  @Test
  void registrace_byvaleho_admin_emailu_roli_neprideli() {
    var res = auth.register(new RegisterRequest("admin@bazar.cz", "heslo-1234", "Admin", "private"), "1.2.3.4");
    assertThat(savedUser().isAdmin()).isFalse();
    assertThat(savedUser().getRoles()).isEmpty();
    assertThat(savedUser().getEmailEnc()).containsExactly(1, 2);
    assertThat(res.token()).isEqualTo("user-token");
  }

  @Test
  void bezny_uzivatel_adminem_neni() {
    auth.register(new RegisterRequest("jan@x.cz", "heslo-1234", "Jan", "private"), "1.2.3.4");
    assertThat(savedUser().isAdmin()).isFalse();
  }

  @Test
  void neznamy_email_ma_obecne_invalid_credentials_a_porovna_heslo_dum() {
    when(users.findByEmailBidxIn(any())).thenReturn(List.of());
    when(encoder.matches(any(), any())).thenReturn(false);
    assertThatThrownBy(() -> auth.login(new LoginRequest("nikdo@x.cz", "heslo-1234"), "1.2.3.4"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_CREDENTIALS"));
    verify(encoder).matches(eq("heslo-1234"), eq("hash"));
  }

  @Test
  void blokovany_uzivatel_se_spatnym_heslem_neni_odhalen() {
    User blocked = new User();
    blocked.setId(4L);
    blocked.setBlockedAt(OffsetDateTime.now());
    when(users.findByEmailBidxIn(any())).thenReturn(List.of(blocked));
    when(encoder.matches(any(), any())).thenReturn(false);
    assertThatThrownBy(() -> auth.login(new LoginRequest("b@x.cz", "spatne-1234"), "1.2.3.4"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_CREDENTIALS"));
  }

  @Test
  void blokovany_uzivatel_se_spravnym_heslem_dostane_account_blocked() {
    User blocked = new User();
    blocked.setId(4L);
    blocked.setBlockedAt(OffsetDateTime.now());
    when(users.findByEmailBidxIn(any())).thenReturn(List.of(blocked));
    when(encoder.matches(any(), any())).thenReturn(true);
    assertThatThrownBy(() -> auth.login(new LoginRequest("b@x.cz", "heslo-1234"), "1.2.3.4"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("ACCOUNT_BLOCKED"));
  }

  @Test
  void odebrany_admin_se_pri_prihlaseni_znovu_nepovysuje_pres_email() {
    User demoted = new User();
    demoted.setId(9L);
    when(users.findByEmailBidxIn(any())).thenReturn(List.of(demoted));
    when(encoder.matches(any(), any())).thenReturn(true);
    var res = auth.login(new LoginRequest("admin@bazar.cz", "heslo-1234"), "1.2.3.4");
    assertThat(res.token()).isEqualTo("user-token");
  }

  private User userWithPassword() {
    User u = new User();
    u.setId(5L);
    u.setPasswordHash("old-hash");
    u.setAuthVersion(2L);
    when(users.findByIdForUpdate(5L)).thenReturn(Optional.of(u));
    return u;
  }

  @Test
  void zmena_hesla_zvysi_verzi_odvola_refresh_a_zapise_verzi_do_redisu() {
    User u = userWithPassword();
    when(encoder.matches("stare-1234", "old-hash")).thenReturn(true);
    when(encoder.matches("nove-12345", "old-hash")).thenReturn(false);
    when(encoder.encode("nove-12345")).thenReturn("new-hash");
    auth.changePassword(5L, new ChangePasswordRequest("stare-1234", "nove-12345"));
    assertThat(u.getPasswordHash()).isEqualTo("new-hash");
    assertThat(u.getAuthVersion()).isEqualTo(3L);
    verify(txOps).revokeAllForUserInTx(u);
    verify(revocations).setAuthVersion(5L, 3L);
  }

  @Test
  void spatne_soucasne_heslo_se_neprijme() {
    userWithPassword();
    when(encoder.matches("spatne-1234", "old-hash")).thenReturn(false);
    assertThatThrownBy(() -> auth.changePassword(5L, new ChangePasswordRequest("spatne-1234", "nove-12345")))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_CURRENT_PASSWORD"));
    verify(txOps, never()).revokeAllForUserInTx(any());
    verify(revocations, never()).setAuthVersion(org.mockito.ArgumentMatchers.anyLong(),
        org.mockito.ArgumentMatchers.anyLong());
  }

  @Test
  void nove_heslo_nesmi_byt_stejne_jako_stare() {
    userWithPassword();
    when(encoder.matches("stare-1234", "old-hash")).thenReturn(true);
    assertThatThrownBy(() -> auth.changePassword(5L, new ChangePasswordRequest("stare-1234", "stare-1234")))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("PASSWORD_UNCHANGED"));
    verify(txOps, never()).revokeAllForUserInTx(any());
  }

  @Test
  void refresh_nad_rate_limitem_na_ip_vrati_429_a_jina_ip_neni_omezena() {
    RateLimitProperties props = new RateLimitProperties();
    props.setRefresh(2);
    AuthService limited = new AuthService(users, encoder, refreshTokens, txOps, revocations,
        mock(LoginRateLimiter.class), new ApiRateLimiter(props), props, emails);
    when(refreshTokens.rotate("token-x"))
        .thenReturn(new cz.bazar.dto.AuthDtos.AuthResponse(1L, "access", "refresh"));

    limited.refresh("token-x", "9.9.9.9");
    limited.refresh("token-x", "9.9.9.9");
    assertThatThrownBy(() -> limited.refresh("token-x", "9.9.9.9"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("RATE_LIMITED"));
    // Limit je na IP — jiný klient od stejné doby pokračuje.
    limited.refresh("token-x", "8.8.8.8");
    verify(refreshTokens, org.mockito.Mockito.times(3)).rotate("token-x");
  }
}
