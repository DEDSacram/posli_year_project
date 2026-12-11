package cz.bazar.service;

import cz.bazar.domain.Listing;
import cz.bazar.domain.ListingImage;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.ListingImageRepository;
import cz.bazar.repository.ListingRepository;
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

/** Nahrávání fotek inzerátu: obsahová validace, limity, EXIF strip. */
class ListingServiceTest {

  private ListingRepository listings;
  private ListingImageRepository images;
  private ListingService service;

  @BeforeEach
  void setUp() {
    listings = mock(ListingRepository.class);
    images = mock(ListingImageRepository.class);
    CurrentUserService current = mock(CurrentUserService.class);
    User seller = new User();
    seller.setId(2L);
    seller.setEmail("s@t.cz");
    when(current.require()).thenReturn(seller);
    Listing l = new Listing();
    l.setId(7L);
    l.setSellerId(2L);
    l.setStatus("active");
    when(listings.findByIdForUpdate(7L)).thenReturn(Optional.of(l));
    when(images.save(any())).thenAnswer(i -> i.getArgument(0));
    service = new ListingService(listings, images, mock(SellerService.class), current,
        mock(UserRepository.class), mock(NotificationService.class),
        mock(SaleTransactionRepository.class));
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
  void validPngIsStrippedAndSaved() throws Exception {
    ListingImage saved = service.addImage(7L, file("image/png", imageBytes("png", 3, 2)));
    assertThat(saved.getMime()).isEqualTo("image/png");
    assertThat(saved.getSortOrder()).isEqualTo(0);
    assertThat(saved.getData()[0]).isEqualTo((byte) 0x89);
  }

  @Test
  void validWebpIsAcceptedAndStoredAsPng() throws Exception {
    // WebP plugin (TwelveMonkeys) umí jen číst — pixely přepisujeme jako PNG bez EXIFu.
    // 1x1 transparentní WebP (bez writeru pluginu nelze vygenerovat za běhu).
    byte[] webp = java.util.Base64.getDecoder().decode(
        "UklGRiIAAABXRUJQVlA4IBYAAAAwAQCdASoBAAEADsD+JaQAA3AAAAAA");
    ListingImage saved = service.addImage(7L, file("image/webp", webp));
    assertThat(saved.getMime()).isEqualTo("image/png");
    assertThat(saved.getData()[0]).isEqualTo((byte) 0x89);
  }
}
