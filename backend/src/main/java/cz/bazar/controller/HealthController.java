package cz.bazar.controller;

import cz.bazar.dto.CommonDtos.HealthResponse;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;

@RestController
public class HealthController {
  private final DataSource dataSource;
  private final StringRedisTemplate redis;

  public HealthController(DataSource dataSource, StringRedisTemplate redis) {
    this.dataSource = dataSource;
    this.redis = redis;
  }

  @GetMapping("/health")
  public ResponseEntity<HealthResponse> health() {
    boolean dbOk;
    try (var c = dataSource.getConnection()) {
      dbOk = c.isValid(2);
    } catch (Exception e) {
      dbOk = false;
    }
    boolean redisOk;
    try {
      String pong = redis.execute((RedisCallback<String>) connection -> connection.ping());
      redisOk = "PONG".equalsIgnoreCase(pong);
    } catch (Exception e) {
      redisOk = false;
    }
    boolean up = dbOk && redisOk;
    HealthResponse body = new HealthResponse(
        up ? "UP" : "DOWN", dbOk ? "UP" : "DOWN", redisOk ? "UP" : "DOWN");
    return up ? ResponseEntity.ok(body) : ResponseEntity.status(503).body(body);
  }
}
