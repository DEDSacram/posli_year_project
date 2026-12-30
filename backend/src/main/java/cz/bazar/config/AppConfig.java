package cz.bazar.config;

import cz.bazar.security.RateLimitProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * Přihlášení obchází AuthenticationManager (vlastní kontrola hesla a stavu účtu
 * v AuthService) — bean proto není potřeba.
 */
@Configuration
@EnableConfigurationProperties({RateLimitProperties.class, ReservationProperties.class})
public class AppConfig {
}
