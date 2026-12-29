package cz.bazar.controller;

import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import javax.sql.DataSource;
import java.util.LinkedHashMap;
import java.util.Map;

@RestController
public class HealthController {
  private final DataSource dataSource;
  private final StringRedisTemplate redis;

  public HealthController(DataSource dataSource, StringRedisTemplate redis) {
    this.dataSource = dataSource;
    this.redis = redis;
  }

  @GetMapping("/health")
  public ResponseEntity<Map<String, String>> health() {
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
    Map<String, String> body = new LinkedHashMap<>();
    boolean up = dbOk && redisOk;
    body.put("status", up ? "UP" : "DOWN");
    body.put("db", dbOk ? "UP" : "DOWN");
    body.put("redis", redisOk ? "UP" : "DOWN");
    return up ? ResponseEntity.ok(body) : ResponseEntity.status(503).body(body);
  }
}
