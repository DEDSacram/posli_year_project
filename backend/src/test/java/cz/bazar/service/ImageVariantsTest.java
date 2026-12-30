package cz.bazar.service;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Odvozené velikosti fotek (thumb/medium): rozměrová matematika, nikdy
 * nezvětšovat, alfa na bílo a výstup je vždy platný JPEG.
 */
class ImageVariantsTest {

  private static BufferedImage rgb(int w, int h) {
    return new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
  }

  private static BufferedImage dimensionsOf(byte[] jpeg) throws Exception {
    assertThat(jpeg.length).isGreaterThan(3);
    // JPEG magic bytes — výstup musí být opravdový JPEG.
    assertThat(jpeg[0] & 0xFF).isEqualTo(0xFF);
    assertThat(jpeg[1] & 0xFF).isEqualTo(0xD8);
    BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(jpeg));
    assertThat(decoded).isNotNull();
    return decoded;
  }

  @Test
  void thumbScalesLongestSideTo320() throws Exception {
    BufferedImage out = dimensionsOf(ImageVariants.thumb(rgb(4000, 3000)));
    assertThat(out.getWidth()).isEqualTo(320);
    assertThat(out.getHeight()).isEqualTo(240);
  }

  @Test
  void thumbWorksForPortrait() throws Exception {
    BufferedImage out = dimensionsOf(ImageVariants.thumb(rgb(3000, 4000)));
    assertThat(out.getWidth()).isEqualTo(240);
    assertThat(out.getHeight()).isEqualTo(320);
  }

  @Test
  void mediumScalesLongestSideTo1280() throws Exception {
    BufferedImage out = dimensionsOf(ImageVariants.medium(rgb(4000, 3000)));
    assertThat(out.getWidth()).isEqualTo(1280);
    assertThat(out.getHeight()).isEqualTo(960);
  }

  @Test
  void neverEnlargesSmallImages() throws Exception {
    BufferedImage thumb = dimensionsOf(ImageVariants.thumb(rgb(100, 80)));
    assertThat(thumb.getWidth()).isEqualTo(100);
    assertThat(thumb.getHeight()).isEqualTo(80);
  }

  @Test
  void transparentPixelsBecomeWhite() throws Exception {
    BufferedImage src = new BufferedImage(64, 64, BufferedImage.TYPE_INT_ARGB);
    // cele průhledné — po překódování do JPEG musi zůstat bílé pozadí.
    byte[] jpeg = ImageVariants.thumb(src);
    BufferedImage out = dimensionsOf(jpeg);
    assertThat(out.getColorModel().hasAlpha()).isFalse();
    int argb = out.getRGB(0, 0);
    // bílá (255,255,255) s tolerancí komprese
    assertThat((argb >> 16) & 0xFF).isGreaterThanOrEqualTo(250);
    assertThat((argb >> 8) & 0xFF).isGreaterThanOrEqualTo(250);
    assertThat(argb & 0xFF).isGreaterThanOrEqualTo(250);
  }

  @Test
  void fitsInChecksLongestSide() {
    assertThat(ImageVariants.fitsIn(2048, 1024, 2048)).isTrue();
    assertThat(ImageVariants.fitsIn(1024, 2048, 2048)).isTrue();
    assertThat(ImageVariants.fitsIn(2049, 10, 2048)).isFalse();
    assertThat(ImageVariants.fitsIn(0, 10, 2048)).isFalse();
  }

  @Test
  void constantsMatchTheSpec() {
    assertThat(ImageVariants.THUMB_MAX_SIDE).isEqualTo(320);
    assertThat(ImageVariants.MEDIUM_MAX_SIDE).isEqualTo(1280);
    assertThat(ImageVariants.FULL_MAX_SIDE).isEqualTo(2048);
    assertThat(ImageVariants.THUMB_QUALITY).isLessThan(ImageVariants.MEDIUM_QUALITY);
    assertThat(ImageVariants.MEDIUM_QUALITY).isLessThan(ImageVariants.FULL_QUALITY);
  }
}
