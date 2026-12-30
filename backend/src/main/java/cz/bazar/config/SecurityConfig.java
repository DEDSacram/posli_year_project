package cz.bazar.config;

import cz.bazar.security.CustomUserDetailsService;
import cz.bazar.security.JwtFilter;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.filter.ForwardedHeaderFilter;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ContentSecurityPolicyHeaderWriter;
import org.springframework.web.cors.*;

import java.util.Arrays;
import java.util.List;

@Configuration
@EnableWebSecurity
public class SecurityConfig {
  private final JwtFilter jwtFilter;
  private final String corsOrigins;

  public SecurityConfig(JwtFilter jwtFilter, @Value("${app.cors-origins:http://localhost:3000}") String corsOrigins) {
    this.jwtFilter = jwtFilter;
    this.corsOrigins = corsOrigins;
  }

  @Bean
  public PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(12); }

  /**
   * Za reverzní proxy (nginx/cloudflared) zapněte TRUSTED_PROXY=true — pak se
   * rate-limity zakládají na X-Forwarded-For místo sdílené IP proxy.
   * Nikdy nezapínejte, pokud aplikace není skutečně schovaná za důvěryhodnou proxy
   * (hlavičku by pak šlo podvrhnout).
   */
  @Bean
  @ConditionalOnProperty(prefix = "app", name = "trusted-proxy", havingValue = "true")
  public ForwardedHeaderFilter forwardedHeaderFilter() {
    return new ForwardedHeaderFilter();
  }

  static void writeJsonError(jakarta.servlet.http.HttpServletResponse res, HttpStatus status,
                             String code, String messageCs) throws java.io.IOException {
    res.setStatus(status.value());
    res.setContentType("application/json;charset=UTF-8");
    String esc = messageCs.replace("\\", "\\\\").replace("\"", "\\\"");
    res.getWriter().write("{\"code\":\"" + code + "\",\"messageCs\":\"" + esc + "\"}");
  }

  @Bean
  public SecurityFilterChain chain(HttpSecurity http) throws Exception {
    http
      .csrf(c -> c.disable())
      .cors(c -> c.configurationSource(corsSource()))
      .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
      // Bez přihlášení vracíme 401 (ne Spring default 403), aby klient poznal,
      // že chybí token, a ne že je token neplatný. Tělo drží jednotný JSON tvar {code, messageCs}.
      .exceptionHandling(e -> e
        .authenticationEntryPoint((req, res, ex) ->
            writeJsonError(res, HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Nejste přihlášeni."))
        .accessDeniedHandler((req, res, ex) ->
            writeJsonError(res, HttpStatus.FORBIDDEN, "FORBIDDEN", "Nemáte oprávnění k této akci.")))
      .headers(h -> h
        .contentSecurityPolicy(csp -> csp.policyDirectives("default-src 'self'; img-src 'self' data:; script-src 'self'"))
        .referrerPolicy(r -> r.policy(org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy.NO_REFERRER)))
      .authorizeHttpRequests(a -> a
        .requestMatchers("/auth/change-password").authenticated()
        .requestMatchers("/health", "/actuator/health", "/actuator/info", "/auth/**", "/error").permitAll()
        .requestMatchers("/files/kyc").permitAll()
        .requestMatchers("/ws", "/ws/**").permitAll()
        .requestMatchers(HttpMethod.GET, "/listings/mine").authenticated()
        .requestMatchers(HttpMethod.GET, "/listings/search", "/listings/feed", "/listings/*", "/listings/*/rights-info",
            "/listings/*/images/*", "/users/*", "/users/*/badges", "/users/*/rating", "/users/*/reviews").permitAll()
        .requestMatchers(HttpMethod.GET, "/geo/**").permitAll()
        .requestMatchers(HttpMethod.GET, "/chat/interest").permitAll()
        .requestMatchers("/admin/verifications/**").hasRole("COMPLIANCE")
        .requestMatchers("/admin/dac7/**").hasRole("FINANCE")
        .requestMatchers("/admin/encryption/**").hasRole("ADMIN")
        .requestMatchers("/admin/audit/**").hasRole("COMPLIANCE")
        .requestMatchers("/admin/users/*/roles").hasRole("ADMIN")
        .requestMatchers("/admin/users/*/restriction").hasRole("COMPLIANCE")
        .requestMatchers("/admin/users/**").hasAnyRole("SUPPORT", "ADMIN")
        .requestMatchers("/admin/moderation/**", "/admin/disputes/**").hasRole("SUPPORT")
        .requestMatchers("/admin/**").hasRole("ADMIN")
        .anyRequest().authenticated())
      .addFilterBefore(jwtFilter, UsernamePasswordAuthenticationFilter.class);
    return http.build();
  }

  @Bean
  public CorsConfigurationSource corsSource() {
    CorsConfiguration cfg = new CorsConfiguration();
    cfg.setAllowedOrigins(Arrays.stream(corsOrigins.split(",")).map(String::trim).toList());
    cfg.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
    // Credentials povolujeme jen pro httpOnly refresh cookie webu; originy jsou explicitní.
    cfg.setAllowedHeaders(List.of("Authorization", "Content-Type", "Accept"));
    cfg.setAllowCredentials(true);
    UrlBasedCorsConfigurationSource src = new UrlBasedCorsConfigurationSource();
    src.registerCorsConfiguration("/**", cfg);
    return src;
  }
}
