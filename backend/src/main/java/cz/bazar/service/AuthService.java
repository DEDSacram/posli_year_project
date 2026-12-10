package cz.bazar.service;

import cz.bazar.domain.User;
import cz.bazar.dto.Dtos.*;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.CustomUserDetailsService;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.LoginRateLimiter;
import cz.bazar.security.RateLimitProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

import java.time.OffsetDateTime;

@Service
@RequiredArgsConstructor
public class AuthService {
  private final UserRepository users;
  private final PasswordEncoder passwordEncoder;
  private final RefreshTokenService refreshTokens;
  private final LoginRateLimiter rateLimiter;
  private final ApiRateLimiter apiLimiter;
  private final RateLimitProperties limits;
  private final CustomUserDetailsService userDetails;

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
    // když v systému ještě žádný administrátor není. Později o právech
    // rozhoduje výhradně sloupec users.is_admin (odebratelné administrátorem).
    if (userDetails.isAdminEmail(r.email()) && !users.existsByAdminTrue()) u.setAdmin(true);
    users.save(u);
    var issued = refreshTokens.issue(u);
    return new AuthResponse(u.getId(), issued.accessToken(), issued.refreshToken());
  }

  public AuthResponse login(LoginRequest r, String ip) {
    rateLimiter.check(ip);
    User u = users.findByEmailIgnoreCase(r.email())
        .orElseThrow(() -> ApiException.unauthorized("INVALID_CREDENTIALS", "Neplatný e-mail nebo heslo."));
    // Přihlášení neprochází AuthenticationManagerem, proto stav účtu kontrolujeme zde.
    if (u.getDeletedAt() != null) {
      throw ApiException.unauthorized("ACCOUNT_DELETED", "Účet byl smazán.");
    }
    if (u.isBlocked()) {
      throw ApiException.forbidden("ACCOUNT_BLOCKED", "Účet byl zablokován administrátorem.");
    }
    if (!passwordEncoder.matches(r.password(), u.getPasswordHash())) {
      throw ApiException.unauthorized("INVALID_CREDENTIALS", "Neplatný e-mail nebo heslo.");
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
}
