package cz.bazar.service;

import cz.bazar.domain.User;
import cz.bazar.dto.Dtos.*;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.CustomUserDetailsService;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.LoginRateLimiter;
import cz.bazar.security.RateLimitProperties;
import cz.bazar.security.TokenRevocationStore;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;

@Service
public class AuthService {
  private final UserRepository users;
  private final PasswordEncoder passwordEncoder;
  private final RefreshTokenService refreshTokens;
  private final RefreshTokenTxOps refreshTxOps;
  private final TokenRevocationStore revocations;
  private final LoginRateLimiter rateLimiter;
  private final ApiRateLimiter apiLimiter;
  private final RateLimitProperties limits;
  private final CustomUserDetailsService userDetails;
  private final String adminBootstrapSecret;

  public AuthService(UserRepository users, PasswordEncoder passwordEncoder,
                     RefreshTokenService refreshTokens, RefreshTokenTxOps refreshTxOps,
                     TokenRevocationStore revocations, LoginRateLimiter rateLimiter,
                     ApiRateLimiter apiLimiter, RateLimitProperties limits,
                     CustomUserDetailsService userDetails,
                     @org.springframework.beans.factory.annotation.Value("${app.admin-bootstrap-secret:}") String adminBootstrapSecret) {
    this.users = users;
    this.passwordEncoder = passwordEncoder;
    this.refreshTokens = refreshTokens;
    this.refreshTxOps = refreshTxOps;
    this.revocations = revocations;
    this.rateLimiter = rateLimiter;
    this.apiLimiter = apiLimiter;
    this.limits = limits;
    this.userDetails = userDetails;
    this.adminBootstrapSecret = adminBootstrapSecret;
  }

  public AuthResponse register(RegisterRequest r, String ip) {
    apiLimiter.check("register:" + ip, limits.getRegister(), "Příliš mnoho registrací. Zkuste to později.");
    if (users.existsByEmailIgnoreCase(r.email())) {
      throw ApiException.conflict("EMAIL_EXISTS", "E-mail je již registrován.");
    }
    User u = new User();
    u.setEmail(r.email().toLowerCase());
    u.setPasswordHash(passwordEncoder.encode(r.password()));
    u.setDisplayName(r.displayName());
    u.setSellerType(r.sellerType());
    u.setCreatedAt(OffsetDateTime.now());
    // Bootstrap administrátora: e-mail z ADMIN_EMAIL dostane roli jen tehdy,
    // když v systému ještě žádný administrátor není. Pokud je nastaven
    // ADMIN_BOOTSTRAP_SECRET, musí registrace nést stejný sekret — okno
    // "kdokoli se zaregistruje první" je pak uzavřené.
    boolean bootstrapOk = adminBootstrapSecret == null || adminBootstrapSecret.isBlank()
        || adminBootstrapSecret.equals(r.bootstrapSecret());
    if (bootstrapOk && userDetails.isAdminEmail(r.email()) && !users.existsByAdminTrue()) u.setAdmin(true);
    users.save(u);
    var issued = refreshTokens.issue(u);
    return new AuthResponse(u.getId(), issued.accessToken(), issued.refreshToken());
  }

  /** Hash pro porovnání u neexistujících účtů — srovná časovou náročnost s reálným účtem. */
  private volatile String dummyHash;

  private String dummyHash() {
    String h = dummyHash;
    if (h == null) {
      h = passwordEncoder.encode("dummy-password-for-timing");
      dummyHash = h;
    }
    return h;
  }

  public AuthResponse login(LoginRequest r, String ip) {
    rateLimiter.check(ip);
    User u = users.findByEmailIgnoreCase(r.email()).orElse(null);
    // Heslo ověříme VŽDY (i pro neexistující e-mail — dummy hash), jinak by
    // odpověď prozrazovala existenci/stav účtu a časování by umožňovalo enumeraci.
    boolean passwordOk = passwordEncoder.matches(r.password(),
        u == null ? dummyHash() : u.getPasswordHash());
    if (u == null || !passwordOk) {
      throw ApiException.unauthorized("INVALID_CREDENTIALS", "Neplatný e-mail nebo heslo.");
    }
    // Teprve po prokázání hesla smí odpověď odhalit stav účtu.
    if (u.getDeletedAt() != null) {
      throw ApiException.unauthorized("ACCOUNT_DELETED", "Účet byl smazán.");
    }
    if (u.isBlocked()) {
      throw ApiException.forbidden("ACCOUNT_BLOCKED", "Účet byl zablokován administrátorem.");
    }
    var issued = refreshTokens.issue(u);
    return new AuthResponse(u.getId(), issued.accessToken(), issued.refreshToken());
  }

  public AuthResponse refresh(String refreshToken) {
    return refreshTokens.rotate(refreshToken);
  }

  /** Odhlášení — zneplatní refresh token (a celou jeho rodinu) na serveru. */
  public void logout(String refreshToken) {
    refreshTokens.revokeFamilyOf(refreshToken);
  }

  /**
   * Změna hesla odhlásí všechny session: zvýší auth_version, odvolá všechny refresh
   * rodiny a do Redisu zapíše novou verzi, proti které filtr odmítne staré access tokeny.
   * Revokační klíč se zapisuje před commitem; když Redis selže, transakce se rollbackne.
   */
  @Transactional
  public void changePassword(Long userId, ChangePasswordRequest r) {
    apiLimiter.check("password:" + userId, limits.getPassword(),
        "Příliš mnoho pokusů o změnu hesla. Zkuste to později.");
    User u = users.findByIdForUpdate(userId)
        .orElseThrow(() -> ApiException.unauthorized("UNAUTHORIZED", "Uživatel neexistuje."));
    if (!passwordEncoder.matches(r.currentPassword(), u.getPasswordHash())) {
      throw ApiException.badRequest("INVALID_CURRENT_PASSWORD", "Současné heslo není správné.");
    }
    if (passwordEncoder.matches(r.newPassword(), u.getPasswordHash())) {
      throw ApiException.badRequest("PASSWORD_UNCHANGED", "Nové heslo se musí lišit od současného.");
    }
    long nextVersion = u.getAuthVersion() + 1;
    u.setPasswordHash(passwordEncoder.encode(r.newPassword()));
    u.setAuthVersion(nextVersion);
    users.save(u);
    refreshTxOps.revokeAllForUserInTx(u);
    revocations.setAuthVersion(userId, nextVersion);
  }
}
