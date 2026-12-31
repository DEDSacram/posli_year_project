package cz.bazar.controller;

import cz.bazar.dto.AuthDtos.*;
import cz.bazar.service.AuthService;
import cz.bazar.service.CurrentUserService;
import jakarta.validation.Valid;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Duration;

/**
 * Autentizace. Refresh token se vedle vrácení v těle (Android klient, testy)
 * nastavuje i jako httpOnly cookie pro web — webový klient ho pak vůbec
 * neukládá do JS přístupného úložiště a obnovu provádí jen přes cookie.
 */
@RestController
@RequestMapping("/auth")
public class AuthController {
  static final String REFRESH_COOKIE = "bazar_refresh";

  private final AuthService auth;
  private final CurrentUserService current;
  public AuthController(AuthService auth, CurrentUserService current) {
    this.auth = auth;
    this.current = current;
  }

  @PostMapping("/register")
  public ResponseEntity<AuthResponse> register(@Valid @RequestBody RegisterRequest r, HttpServletRequest req,
                                               HttpServletResponse resp) {
    var res = auth.register(r, req.getRemoteAddr());
    setRefreshCookie(resp, req, res.refreshToken());
    return ResponseEntity.status(201).body(res);
  }

  @PostMapping("/login")
  public ResponseEntity<AuthResponse> login(@Valid @RequestBody LoginRequest r, HttpServletRequest req,
                                             HttpServletResponse resp) {
    var res = auth.login(r, ip(req));
    setRefreshCookie(resp, req, res.refreshToken());
    return ResponseEntity.ok(res);
  }

  @PostMapping("/refresh")
  public ResponseEntity<AuthResponse> refresh(@Valid @RequestBody(required = false) RefreshRequest r,
                                              HttpServletRequest req, HttpServletResponse resp) {
    var res = auth.refresh(resolveRefreshToken(r, req), ip(req));
    setRefreshCookie(resp, req, res.refreshToken());
    return ResponseEntity.ok(res);
  }

  /** Odhlášení — zneplatní refresh token na serveru a smaže cookie. */
  @PostMapping("/logout")
  public ResponseEntity<Void> logout(@Valid @RequestBody(required = false) RefreshRequest r,
                                     HttpServletRequest req, HttpServletResponse resp) {
    auth.logout(resolveRefreshToken(r, req));
    clearRefreshCookie(resp, req);
    return ResponseEntity.noContent().build();
  }

  /**
   * Změna hesla přihlášeného uživatele. Zneplatní všechny jeho session včetně
   * aktuální, proto odpověď maže refresh cookie a klient se musí znovu přihlásit.
   */
  @PostMapping("/change-password")
  public ResponseEntity<Void> changePassword(@Valid @RequestBody ChangePasswordRequest r,
                                             HttpServletRequest req, HttpServletResponse resp) {
    Long userId = current.requireId();
    auth.changePassword(userId, r);
    clearRefreshCookie(resp, req);
    return ResponseEntity.noContent().build();
  }

  static String ip(HttpServletRequest req) {
    return req.getRemoteAddr();
  }

  /** Tělo má přednost (Android/testy), jinak httpOnly cookie (web). */
  static String resolveRefreshToken(RefreshRequest r, HttpServletRequest req) {
    if (r != null && r.refreshToken() != null && !r.refreshToken().isBlank()) return r.refreshToken();
    if (req.getCookies() != null) {
      for (Cookie c : req.getCookies()) {
        if (REFRESH_COOKIE.equals(c.getName()) && c.getValue() != null && !c.getValue().isBlank()) {
          return c.getValue();
        }
      }
    }
    return null;
  }

  private void setRefreshCookie(HttpServletResponse resp, HttpServletRequest req, String token) {
    ResponseCookie cookie = ResponseCookie.from(REFRESH_COOKIE, token)
        .httpOnly(true)
        .secure(isSecureRequest(req))
        .sameSite("Lax")
        // Path=/, ne /auth: web volá /api/auth/* (stejný origin přes nginx proxy),
        // cookie s Path=/auth by prohlížeč na /api/auth/refresh nikdy neposlal.
        .path("/")
        .maxAge(Duration.ofDays(30))
        .build();
    resp.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
  }

  private void clearRefreshCookie(HttpServletResponse resp, HttpServletRequest req) {
    ResponseCookie cookie = ResponseCookie.from(REFRESH_COOKIE, "")
        .httpOnly(true)
        .secure(isSecureRequest(req))
        .sameSite("Lax")
        .path("/")
        .maxAge(Duration.ZERO)
        .build();
    resp.addHeader(HttpHeaders.SET_COOKIE, cookie.toString());
  }

  /** Přes HTTPS (přímo, nebo od proxy/tunelu přes X-Forwarded-Proto) má cookie nést Secure. */
  static boolean isSecureRequest(HttpServletRequest req) {
    return req.isSecure() || "https".equalsIgnoreCase(req.getHeader("X-Forwarded-Proto"));
  }
}
