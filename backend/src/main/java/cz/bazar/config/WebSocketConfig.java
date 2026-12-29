package cz.bazar.config;

import cz.bazar.realtime.RealtimeHub;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.socket.config.annotation.EnableWebSocket;
import org.springframework.web.socket.config.annotation.WebSocketConfigurer;
import org.springframework.web.socket.config.annotation.WebSocketHandlerRegistry;

import java.util.Arrays;

/** WebSocket endpoint `/ws` pro živé zprávy a upozornění (autentizace první zprávou). */
@Configuration
@EnableWebSocket
public class WebSocketConfig implements WebSocketConfigurer {
  private final RealtimeHub hub;
  private final String[] allowedOrigins;

  public WebSocketConfig(RealtimeHub hub,
                         @Value("${app.cors-origins:http://localhost:3000}") String corsOrigins) {
    this.hub = hub;
    this.allowedOrigins = Arrays.stream(corsOrigins.split(","))
        .map(String::trim).filter(s -> !s.isEmpty()).toArray(String[]::new);
  }

  @Override
  public void registerWebSocketHandlers(WebSocketHandlerRegistry registry) {
    var handler = registry.addHandler(hub, "/ws");
    if (allowedOrigins.length > 0) handler.setAllowedOriginPatterns(allowedOrigins);
  }
}
