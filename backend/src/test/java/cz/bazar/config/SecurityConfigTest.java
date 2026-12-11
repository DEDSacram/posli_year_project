package cz.bazar.config;

import cz.bazar.security.JwtFilter;
import org.junit.jupiter.api.Test;
import org.springframework.web.cors.CorsConfiguration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

/** CORS: credentials jen kvůli httpOnly refresh cookie, originy explicitní, žádné wildcard hlavičky. */
class SecurityConfigTest {

  @Test
  void corsAllowsCredentialsOnlyForExplicitOrigins() {
    var request = new org.springframework.mock.web.MockHttpServletRequest();
    request.setRequestURI("/listings");
    var config = new SecurityConfig(mock(JwtFilter.class), "http://localhost:3000")
        .corsSource().getCorsConfiguration(request);

    assertThat(config).isNotNull();
    assertThat(config.getAllowCredentials()).isTrue();
    assertThat(config.getAllowedHeaders())
        .containsExactly("Authorization", "Content-Type", "Accept");
    assertThat(config.getAllowedOrigins()).containsExactly("http://localhost:3000");
  }
}
