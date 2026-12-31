package cz.bazar.controller;

import cz.bazar.dto.CommonDtos.GeoPlaceResponse;
import cz.bazar.dto.CommonDtos.ReverseGeoResponse;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.RateLimitProperties;
import cz.bazar.service.GeoService;
import jakarta.servlet.http.HttpServletRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/geo")
@RequiredArgsConstructor
public class GeoController {
  private final GeoService geo;
  private final ApiRateLimiter rateLimiter;
  private final RateLimitProperties limits;

  private void checkLimit(HttpServletRequest req) {
    // Veřejné endpointy bez přihlášení — limit chrání před zneužitím Nominatim kvóty.
    rateLimiter.check("geo:" + req.getRemoteAddr(), limits.getGeo(),
        "Příliš mnoho dotazů na geokódování. Zkuste to později.");
  }

  @GetMapping("/zip")
  public GeoPlaceResponse zip(@RequestParam String zip,
      @RequestParam(defaultValue = "cz") String country, HttpServletRequest req) {
    checkLimit(req);
    return geo.zipToCoords(zip, country);
  }

  @GetMapping("/reverse")
  public ReverseGeoResponse reverse(@RequestParam double lat, @RequestParam double lon,
      HttpServletRequest req) {
    checkLimit(req);
    return geo.reverse(lat, lon);
  }
}
