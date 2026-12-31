package cz.bazar.service;

import cz.bazar.exception.ApiException;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.net.http.HttpClient;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Geokódování přes (mock) Nominatim: parsování, cache, chyby bez sítě. */
class GeoServiceTest {

  private MockWebServer server;
  private GeoService geo;

  @BeforeEach
  void setUp() throws Exception {
    server = new MockWebServer();
    server.start();
    geo = new GeoService(server.url("/").toString(), HttpClient.newHttpClient());
  }

  @AfterEach
  void tearDown() throws Exception {
    server.shutdown();
  }

  @Test
  void zipParsesCityAndCoordsAndCaches() throws Exception {
    server.enqueue(new MockResponse().setResponseCode(200).setBody(
        "[{\"lat\":\"50.0755\",\"lon\":\"14.4378\",\"address\":{\"city\":\"Praha\"}}]"));

    var first = geo.zipToCoords("110 00", "cz");
    var second = geo.zipToCoords("11000", "cz");

    assertThat(first.city()).isEqualTo("Praha");
    assertThat(first.zip()).isEqualTo("11000");
    assertThat(second).isEqualTo(first);
    assertThat(server.getRequestCount()).isEqualTo(1); // druhá odpověď z cache
    assertThat(server.takeRequest().getPath()).contains("postalcode=11000");
  }

  @Test
  void reverseParsesCityAndZip() {
    server.enqueue(new MockResponse().setResponseCode(200).setBody(
        "{\"address\":{\"city\":\"Brno\",\"postcode\":\"602 00\"}}"));

    var out = geo.reverse(49.1951, 16.6068);

    assertThat(out.city()).isEqualTo("Brno");
    assertThat(out.zip()).isEqualTo("60200");
  }

  @Test
  void invalidZipRejectedWithoutNetwork() {
    assertThatThrownBy(() -> geo.zipToCoords("abc", "cz"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_ZIP"));
    assertThat(server.getRequestCount()).isEqualTo(0);
  }

  @Test
  void upstreamErrorBecomesGeoUnavailable() {
    server.enqueue(new MockResponse().setResponseCode(500));
    assertThatThrownBy(() -> geo.zipToCoords("11000", "cz"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("GEO_UNAVAILABLE"));
  }

  @Test
  void unknownZipIs404() {
    server.enqueue(new MockResponse().setResponseCode(200).setBody("[]"));
    assertThatThrownBy(() -> geo.zipToCoords("99999", "cz"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("ZIP_NOT_FOUND"));
  }
}
