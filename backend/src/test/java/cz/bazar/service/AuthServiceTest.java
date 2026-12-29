package cz.bazar.service;

import cz.bazar.domain.User;
import cz.bazar.dto.Dtos.ChangePasswordRequest;
import cz.bazar.dto.Dtos.LoginRequest;
import cz.bazar.dto.Dtos.RegisterRequest;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.CustomUserDetailsService;
import cz.bazar.security.LoginRateLimiter;
import cz.bazar.security.RateLimitProperties;
import cz.bazar.security.TokenRevocationStore;
import cz.bazar.service.RefreshTokenTxOps.IssuedTokens;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** Role administrátora se odvozuje z DB příznaku a změna hesla odvolá všechny session. */
class AuthServiceTest {

  private UserRepository users;
  private PasswordEncoder encoder;
  private RefreshTokenService refreshTokens;
  private RefreshTokenTxOps txOps;
  private TokenRevocationStore revocations;
  private CustomUserDetailsService userDetails;
  private AuthService auth;

  @BeforeEach
  void setUp() {
    users = mock(UserRepository.class);
    encoder = mock(PasswordEncoder.class);
    refreshTokens = mock(RefreshTokenService.class);
    txOps = mock(RefreshTokenTxOps.class);
    revocations = mock(TokenRevocationStore.class);
    userDetails = mock(CustomUserDetailsService.class);
    auth = new AuthService(users, encoder, refreshTokens, txOps, revocations,
        mock(LoginRateLimiter.class), mock(ApiRateLimiter.class), new RateLimitProperties(), userDetails, "");
    when(users.existsByEmailIgnoreCase(any())).thenReturn(false);
    when(encoder.encode(any())).thenReturn("hash");
    when(refreshTokens.issue(any())).thenAnswer(i -> {
      User u = i.getArgument(0);
      return new IssuedTokens(u.isAdmin() ? "admin-token" : "user-token", "refresh-token");
    });
  }

  private User savedUser() {
    ArgumentCaptor<User> captor = ArgumentCaptor.forClass(User.class);
    verify(users, org.mockito.Mockito.atLeastOnce()).save(captor.capture());
    return captor.getAllValues().get(captor.getAllValues().size() - 1);
  }

  @Test
  void prvni_registrace_admin_emailu_v_systemu_bez_admina_privilegium_da() {
    when(userDetails.isAdminEmail("admin@bazar.cz")).thenReturn(true);
    when(users.existsByAdminTrue()).thenReturn(false);
    when(users.save(any())).thenAnswer(i -> i.getArgument(0));

    var res = auth.register(new RegisterRequest("admin@bazar.cz", "heslo-1234", "Admin", "private", null), "1.2.3.4");

    assertThat(savedUser().isAdmin()).isTrue();
    assertThat(res.token()).isEqualTo("admin-token");
  }

  @Test
  void registrace_admin_emailu_kdyzuz_admin_existuje_privilegium_neda() {
    when(userDetails.isAdminEmail("admin@bazar.cz")).thenReturn(true);
    when(users.existsByAdminTrue()).thenReturn(true);
    when(users.save(any())).thenAnswer(i -> i.getArgument(0));

    var res = auth.register(new RegisterRequest("admin@bazar.cz", "heslo-1234", "Admin", "private", null), "1.2.3.4");

    assertThat(savedUser().isAdmin()).isFalse();
    assertThat(res.token()).isEqualTo("user-token");
  }

  @Test
  void bootstrap_sekret_vynucuje_tajnost_prvni_registrace() {
    AuthService guarded = new AuthService(users, encoder, refreshTokens, txOps, revocations,
        mock(LoginRateLimiter.class), mock(ApiRateLimiter.class), new RateLimitProperties(), userDetails, "tajny-bootstrap");
    when(userDetails.isAdminEmail("admin@bazar.cz")).thenReturn(true);
    when(users.existsByAdminTrue()).thenReturn(false);
    when(users.save(any())).thenAnswer(i -> i.getArgument(0));

    // chybějící i špatný sekret → účet vznikne, ale bez admin role
    guarded.register(new RegisterRequest("admin@bazar.cz", "heslo-1234", "Admin", "private", null), "1.2.3.4");
    assertThat(savedUser().isAdmin()).isFalse();

    // správný sekret → první administrátor
    var res = guarded.register(new RegisterRequest("admin@bazar.cz", "heslo-1234", "Admin", "private",
        "tajny-bootstrap"), "1.2.3.4");
    assertThat(savedUser().isAdmin()).isTrue();
    assertThat(res.token()).isEqualTo("admin-token");
  }

  @Test
  void bezny_uzivatel_adminem_neni_ani_kdyz_admin_v_systemu_neexistuje() {
    when(userDetails.isAdminEmail("jan@x.cz")).thenReturn(false);
    when(users.save(any())).thenAnswer(i -> i.getArgument(0));

    auth.register(new RegisterRequest("jan@x.cz", "heslo-1234", "Jan", "private", null), "1.2.3.4");

    assertThat(savedUser().isAdmin()).isFalse();
  }

  @Test
  void neznamy_email_ma_obecne_invalid_credentials_a_porovna_heslo_dum() {
    when(users.findByEmailIgnoreCase("nikdo@x.cz")).thenReturn(Optional.empty());
    when(encoder.matches(any(), any())).thenReturn(false);

    assertThatThrownBy(() -> auth.login(new LoginRequest("nikdo@x.cz", "heslo-1234"), "1.2.3.4"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_CREDENTIALS"));
    verify(encoder).matches(eq("heslo-1234"), eq("hash")); // dummy hash z encode()
  }

  @Test
  void blokovany_uzivatel_se_spatnym_heslem_neni_odhalen() {
    User blocked = new User();
    blocked.setId(4L);
    blocked.setEmail("b@x.cz");
    blocked.setBlockedAt(java.time.OffsetDateTime.now());
    when(users.findByEmailIgnoreCase("b@x.cz")).thenReturn(Optional.of(blocked));
    when(encoder.matches(any(), any())).thenReturn(false);

    assertThatThrownBy(() -> auth.login(new LoginRequest("b@x.cz", "spatne-1234"), "1.2.3.4"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_CREDENTIALS"));
  }

  @Test
  void blokovany_uzivatel_se_spravnym_heslem_dostane_account_blocked() {
    User blocked = new User();
    blocked.setId(4L);
    blocked.setEmail("b@x.cz");
    blocked.setBlockedAt(java.time.OffsetDateTime.now());
    when(users.findByEmailIgnoreCase("b@x.cz")).thenReturn(Optional.of(blocked));
    when(encoder.matches(any(), any())).thenReturn(true);

    assertThatThrownBy(() -> auth.login(new LoginRequest("b@x.cz", "heslo-1234"), "1.2.3.4"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("ACCOUNT_BLOCKED"));
  }

  @Test
  void odebrany_admin_se_pri_prihlaseni_znovu_nepovysuje_pres_email() {
    User demoted = new User();
    demoted.setId(9L);
    demoted.setEmail("admin@bazar.cz");
    demoted.setAdmin(false);
    when(users.findByEmailIgnoreCase("admin@bazar.cz")).thenReturn(Optional.of(demoted));
    when(encoder.matches("heslo-1234", null)).thenReturn(true);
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
    when(encoder.matches("stare-1234", "old-hash")).thenReturn(true);

    assertThatThrownBy(() -> auth.changePassword(5L, new ChangePasswordRequest("stare-1234", "stare-1234")))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("PASSWORD_UNCHANGED"));
    verify(txOps, never()).revokeAllForUserInTx(any());
  }
}
