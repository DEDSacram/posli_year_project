package cz.bazar.dto;

import java.util.List;

/** Sdílené DTO napříč doménami. */
public class CommonDtos {

  /** Stránkovaný výpis — všude stejný tvar `{data, nextCursor}`. */
  public record Page<T>(List<T> data, String nextCursor) {}

  /** health endpoint: stav aplikace, DB a Redis. */
  public record HealthResponse(String status, String db, String redis) {}

  /** Výsledek přepsání PSČ na souřadnice (GET /geo/zip). */
  public record GeoPlaceResponse(String zip, String city, double lat, double lon) {}

  /** Reverzní překlad souřadnic na město/PSČ (GET /geo/reverse) — jiné pořadí klíčů jako GeoPlace. */
  public record ReverseGeoResponse(String city, String zip, double lat, double lon) {}
}
