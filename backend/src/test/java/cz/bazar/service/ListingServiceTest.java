package cz.bazar.service;

import cz.bazar.domain.Listing;
import cz.bazar.domain.ListingImage;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.ListingImageRepository;
import cz.bazar.repository.ListingRepository;
import cz.bazar.repository.ReservationRepository;
import cz.bazar.repository.SaleTransactionRepository;
import cz.bazar.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** Nahrávání fotek inzerátu: obsahová validace, limity, kanonická normalizace. */
class ListingServiceTest {

  private ListingRepository listings;
  private ListingImageRepository images;
  private CurrentUserService current;
  private ListingService service;

  @BeforeEach
  void setUp() {
    listings = mock(ListingRepository.class);
    images = mock(ListingImageRepository.class);
    current = mock(CurrentUserService.class);
    User seller = new User();
    seller.setId(2L);
    when(current.require()).thenReturn(seller);
    Listing l = new Listing();
    l.setId(7L);
    l.setSellerId(2L);
    l.setStatus("active");
    when(listings.findByIdForUpdate(7L)).thenReturn(Optional.of(l));
    when(images.save(any())).thenAnswer(i -> i.getArgument(0));
    service = new ListingService(listings, images, mock(SellerService.class), current,
        mock(UserRepository.class), mock(NotificationService.class),
        mock(SaleTransactionRepository.class), mock(ReservationRepository.class));
  }

  private static byte[] imageBytes(String format, int w, int h) throws Exception {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    if (!ImageIO.write(img, format, out)) throw new IllegalStateException("no writer for " + format);
    return out.toByteArray();
  }

  private MockMultipartFile file(String mime, byte[] content) {
    return new MockMultipartFile("file", "foto", mime, content);
  }

  @Test
  void fakePngContentIsRejected() {
    var f = file("image/png", "tohle neni png".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    assertThatThrownBy(() -> service.addImage(7L, f))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_MIME"));
  }

  @Test
  void declaredMimeMustMatchContent() throws Exception {
    var f = file("image/jpeg", imageBytes("png", 2, 2));
    assertThatThrownBy(() -> service.addImage(7L, f))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_MIME"));
  }

  @Test
  void eleventhImageIsRejected() throws Exception {
    List<ListingImage> ten = new ArrayList<>();
    for (int i = 0; i < 10; i++) ten.add(new ListingImage());
    when(images.findByListingIdOrderBySortOrderAscIdAsc(7L)).thenReturn(ten);

    assertThatThrownBy(() -> service.addImage(7L, file("image/png", imageBytes("png", 2, 2))))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("IMAGE_LIMIT"));
  }

  @Test
  void oversizedDimensionsRejectedFromHeader() throws Exception {
    var f = file("image/png", imageBytes("png", 8001, 1));
    assertThatThrownBy(() -> service.addImage(7L, f))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_IMAGE"));
  }

  @Test
  void validPngIsConvertedToCanonicalJpeg() throws Exception {
    ListingImage saved = service.addImage(7L, file("image/png", imageBytes("png", 3, 2)));
    assertThat(saved.getMime()).isEqualTo("image/jpeg");
    assertThat(saved.getSortOrder()).isEqualTo(0);
    assertThat(saved.getData()[0] & 0xFF).isEqualTo(0xFF);
    assertThat(saved.getData()[1] & 0xFF).isEqualTo(0xD8);
    assertThat(saved.getWidth()).isEqualTo(3);
    assertThat(saved.getHeight()).isEqualTo(2);
  }

  @Test
  void validWebpIsAcceptedAndStoredAsJpeg() throws Exception {
    // 1x1 transparentní WebP (bez writeru pluginu nelze vygenerovat za běhu).
    byte[] webp = java.util.Base64.getDecoder().decode(
        "UklGRiIAAABXRUJQVlA4IBYAAAAwAQCdASoBAAEADsD+JaQAA3AAAAAA");
    ListingImage saved = service.addImage(7L, file("image/webp", webp));
    assertThat(saved.getMime()).isEqualTo("image/jpeg");
    assertThat(saved.getData()[0] & 0xFF).isEqualTo(0xFF);
    assertThat(saved.getData()[1] & 0xFF).isEqualTo(0xD8);
  }

  @Test
  void cleanJpegWithoutMetadataIsStoredAsIs() throws Exception {
    // „Čistý" JPEG (žádné APP1/APP13) v limitu rozměrů → žádné překódování,
    // bajty klienta uložené doslova (žádný druhý ztrátový průchod).
    byte[] input = imageBytes("jpeg", 100, 80);
    assertThat(ImageOrientation.hasMetadata(input)).isFalse();
    ListingImage saved = service.addImage(7L, file("image/jpeg", input));
    assertThat(saved.getData()).isEqualTo(input);
    assertThat(saved.getMime()).isEqualTo("image/jpeg");
    assertThat(saved.getWidth()).isEqualTo(100);
    assertThat(saved.getHeight()).isEqualTo(80);
    // Varianty i tak vznikají — z dekódování, které server stejně musí udělat.
    assertThat(saved.getThumbData()).isNotNull();
    assertThat(saved.getMediumData()).isNotNull();
  }

  @Test
  void pngExifOrientationIsApplied() throws Exception {
    // PNG eXIf chunk (orientace 6 = otočení o 90° CW) — 4×2 → uložené 2×4.
    byte[] png = ImageOrientationTest.pngWithExif(4, 2, ImageOrientationTest.orientationTiff(true, 6));
    ListingImage saved = service.addImage(7L, file("image/png", png));
    assertThat(saved.getWidth()).isEqualTo(2);
    assertThat(saved.getHeight()).isEqualTo(4);
    assertThat(saved.getMime()).isEqualTo("image/jpeg");
    BufferedImage full = ImageIO.read(new java.io.ByteArrayInputStream(saved.getData()));
    assertThat(full.getWidth()).isEqualTo(2);
    assertThat(full.getHeight()).isEqualTo(4);
  }

  @Test
  void oversizedPhotoIsCappedToFullMaxSide() throws Exception {
    ListingImage saved = service.addImage(7L, file("image/jpeg", imageBytes("jpeg", 3000, 1500)));
    assertThat(saved.getWidth()).isEqualTo(2048);
    assertThat(saved.getHeight()).isEqualTo(1024);
    BufferedImage full = ImageIO.read(new java.io.ByteArrayInputStream(saved.getData()));
    assertThat(full.getWidth()).isEqualTo(2048);
    assertThat(full.getHeight()).isEqualTo(1024);
  }

  @Test
  void exifOrientationIsAppliedAndMetadataStripped() throws Exception {
    byte[] withExif = withExifOrientation(imageBytes("jpeg", 4, 2), 6);
    ListingImage saved = service.addImage(7L, file("image/jpeg", withExif));
    // Orientace 6 (otočení o 90° CW) prohodí rozměry.
    assertThat(saved.getWidth()).isEqualTo(2);
    assertThat(saved.getHeight()).isEqualTo(4);
    BufferedImage full = ImageIO.read(new java.io.ByteArrayInputStream(saved.getData()));
    assertThat(full.getWidth()).isEqualTo(2);
    assertThat(full.getHeight()).isEqualTo(4);
    assertThat(new String(saved.getData(), java.nio.charset.StandardCharsets.ISO_8859_1))
        .doesNotContain("Exif");
  }

  private static byte[] withExifOrientation(byte[] jpeg, int orientation) throws Exception {
    byte[] tiff = {
        'I', 'I', 42, 0, 8, 0, 0, 0,
        1, 0,
        0x12, 0x01, 3, 0, 1, 0, 0, 0, (byte) orientation, 0, 0, 0,
        0, 0, 0, 0
    };
    int app1Len = 2 + 6 + tiff.length;
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(jpeg, 0, 2);
    out.write(0xFF);
    out.write(0xE1);
    out.write((app1Len >> 8) & 0xFF);
    out.write(app1Len & 0xFF);
    out.writeBytes("Exif\0\0".getBytes(java.nio.charset.StandardCharsets.ISO_8859_1));
    out.writeBytes(tiff);
    out.write(jpeg, 2, jpeg.length - 2);
    return out.toByteArray();
  }

  @Test
  void addImageGeneratesThumbAndMediumVariants() throws Exception {
    ListingImage saved = service.addImage(7L, file("image/jpeg", imageBytes("jpeg", 2000, 1000)));
    assertThat(saved.getWidth()).isEqualTo(2000);
    assertThat(saved.getHeight()).isEqualTo(1000);
    // Obě varianty musí vzniknout jako JPEG z tentého dekódování.
    assertThat(saved.getThumbData()).isNotNull();
    assertThat(saved.getThumbData()[0] & 0xFF).isEqualTo(0xFF);
    assertThat(saved.getMediumData()).isNotNull();
    assertThat(saved.getMediumData()[0] & 0xFF).isEqualTo(0xFF);
    var thumb = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(saved.getThumbData()));
    assertThat(thumb.getWidth()).isEqualTo(320);
    assertThat(thumb.getHeight()).isEqualTo(160);
    var medium = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(saved.getMediumData()));
    assertThat(medium.getWidth()).isEqualTo(1280);
  }

  // -- getImage: varianty, fallback a lazy backfill -------------------------

  private ListingImage legacyImage(int w, int h) throws Exception {
    ListingImage img = new ListingImage();
    img.setId(11L);
    img.setListingId(7L);
    img.setData(imageBytes("png", w, h));
    img.setMime("image/png");
    when(images.findById(11L)).thenReturn(Optional.of(img));
    Listing l = new Listing();
    l.setId(7L);
    l.setSellerId(2L);
    l.setStatus("active");
    when(listings.findById(7L)).thenReturn(Optional.of(l));
    return img;
  }

  @Test
  void getImageReturnsFullByDefault() throws Exception {
    legacyImage(100, 80);
    var served = service.getImage(7L, 11L, null, null);
    assertThat(served.mime()).isEqualTo("image/png");
    assertThat(served.data()[0]).isEqualTo((byte) 0x89);
  }

  @Test
  void missingVariantIsBackfilledFromFullData() throws Exception {
    ListingImage img = legacyImage(2000, 1000);
    assertThat(img.getThumbData()).isNull();
    var served = service.getImage(7L, 11L, null, "thumb");
    assertThat(served.mime()).isEqualTo("image/jpeg");
    assertThat(served.data()[0] & 0xFF).isEqualTo(0xFF);
    // Lazy backfill: varianta se uložila do entity (dirty checking v transakci).
    assertThat(img.getThumbData()).isNotNull();
    var thumb = javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(served.data()));
    assertThat(thumb.getWidth()).isEqualTo(320);
  }

  @Test
  void missingMediumFallsBackToFull() throws Exception {
    // Stará fotka s poškozenými daty: medium nelze vygenerovat → full (jako dnes).
    ListingImage img = legacyImage(100, 80);
    img.setData("nic".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    var served = service.getImage(7L, 11L, null, "medium");
    assertThat(served.mime()).isEqualTo("image/png");
    assertThat(img.getMediumData()).isNull();
  }

  @Test
  void unknownVariantIsRejected() throws Exception {
    legacyImage(100, 80);
    assertThatThrownBy(() -> service.getImage(7L, 11L, null, "huge"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_VARIANT"));
  }

  // -- toMaps: poloha vidí přesně jen vlastník inzerátu -----------------------

  private Listing locatedListing() {
    Listing l = new Listing();
    l.setId(7L);
    l.setSellerId(2L);
    l.setStatus("active");
    l.setPriceCzk(new java.math.BigDecimal("100"));
    l.setCity("Praha");
    l.setLat(50.0755431);
    l.setLon(14.4378123);
    return l;
  }

  @Test
  void anonymny_divak_dostane_polohu_zaokrouhlenou_na_1km() {
    // current.optionalId() není naplánován → anonymní divák.
    var map = service.toMap(locatedListing());
    assertThat(map.get("lat")).isEqualTo(50.08);
    assertThat(map.get("lon")).isEqualTo(14.44);
  }

  @Test
  void vlastnik_inzeratu_vidi_presne_souradnice() {
    when(current.optionalId()).thenReturn(2L);
    var map = service.toMap(locatedListing());
    assertThat(map.get("lat")).isEqualTo(50.0755431);
    assertThat(map.get("lon")).isEqualTo(14.4378123);
  }

  @Test
  void cizi_pihlasen_uzivatel_take_dostane_zaokrouhlenou_polohu() {
    when(current.optionalId()).thenReturn(99L);
    var map = service.toMap(locatedListing());
    assertThat(map.get("lat")).isEqualTo(50.08);
    assertThat(map.get("lon")).isEqualTo(14.44);
  }
}
