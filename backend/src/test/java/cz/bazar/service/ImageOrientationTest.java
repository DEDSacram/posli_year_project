package cz.bazar.service;

import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * EXIF orientace (metadata-extractor: JPEG APP1, PNG eXIf) a detekce metadat
 * (APP1/APP13 marker walk), včetně tolerance vůči poškozeným nebo cizím bajtům.
 */
class ImageOrientationTest {

  private static byte[] plainJpeg() throws Exception {
    BufferedImage img = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    assertThat(ImageIO.write(img, "jpeg", out)).isTrue();
    return out.toByteArray();
  }

  /** TIFF struktura s jedinou položkou: tag orientace (0x0112) = hodnota. */
  static byte[] orientationTiff(boolean littleEndian, int orientation) {
    byte[] a = littleEndian ? new byte[]{(byte) orientation} : new byte[]{(byte) (orientation >> 8)};
    byte[] b = littleEndian ? new byte[]{0} : new byte[]{(byte) orientation};
    byte[] one = littleEndian ? new byte[]{1, 0, 0, 0} : new byte[]{0, 0, 0, 1};
    byte[] magic = littleEndian ? new byte[]{42, 0} : new byte[]{0, 42};
    byte[] eight = littleEndian ? new byte[]{8, 0, 0, 0} : new byte[]{0, 0, 0, 8};
    byte[] count = littleEndian ? new byte[]{1, 0} : new byte[]{0, 1};
    byte[] tag = littleEndian ? new byte[]{0x12, 0x01} : new byte[]{0x01, 0x12};
    byte[] type = littleEndian ? new byte[]{3, 0} : new byte[]{0, 3};
    byte[] endian = littleEndian ? new byte[]{'I', 'I'} : new byte[]{'M', 'M'};
    return concat(endian, magic, eight, count, tag, type, one, a, b, new byte[6]);
  }

  private static byte[] concat(byte[]... parts) {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    for (byte[] part : parts) out.writeBytes(part);
    return out.toByteArray();
  }

  /** Vloží APP1/Exif segment s orientací těsně za SOI. */
  private static byte[] withApp1Exif(byte[] jpeg, byte[] tiff) throws Exception {
    return withSegment(jpeg, 0xE1, concat("Exif\0\0".getBytes(StandardCharsets.ISO_8859_1), tiff));
  }

  private static byte[] withSegment(byte[] jpeg, int marker, byte[] payload) throws Exception {
    int len = 2 + payload.length;
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(jpeg, 0, 2);
    out.write(0xFF);
    out.write(marker);
    out.write((len >> 8) & 0xFF);
    out.write(len & 0xFF);
    out.writeBytes(payload);
    out.write(jpeg, 2, jpeg.length - 2);
    return out.toByteArray();
  }

  /** PNG rozměrů w×h s eXIf chunkem (TIFF s orientací) vloženým těsně za IHDR. */
  static byte[] pngWithExif(int w, int h, byte[] tiff) throws Exception {
    BufferedImage img = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    ByteArrayOutputStream png = new ByteArrayOutputStream();
    assertThat(ImageIO.write(img, "png", png)).isTrue();
    byte[] src = png.toByteArray();
    // PNG: 8B signatura + IHDR chunk (4 délka + 4 typ + 13 data + 4 CRC = 25B).
    int insertAt = 8 + 25;
    CRC32 crc = new CRC32();
    crc.update("eXIf".getBytes(StandardCharsets.US_ASCII));
    crc.update(tiff);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(src, 0, insertAt);
    out.write((tiff.length >> 24) & 0xFF);
    out.write((tiff.length >> 16) & 0xFF);
    out.write((tiff.length >> 8) & 0xFF);
    out.write(tiff.length & 0xFF);
    out.writeBytes("eXIf".getBytes(StandardCharsets.US_ASCII));
    out.writeBytes(tiff);
    long crcValue = crc.getValue();
    out.write((int) ((crcValue >> 24) & 0xFF));
    out.write((int) ((crcValue >> 16) & 0xFF));
    out.write((int) ((crcValue >> 8) & 0xFF));
    out.write((int) (crcValue & 0xFF));
    out.write(src, insertAt, src.length - insertAt);
    return out.toByteArray();
  }

  @Test
  void cleanJpegHasNoMetadataAndNoOrientation() throws Exception {
    byte[] jpeg = plainJpeg();
    assertThat(ImageOrientation.hasMetadata(jpeg)).isFalse();
    assertThat(ImageOrientation.orientation(jpeg)).isEqualTo(1);
  }

  @Test
  void exifSegmentIsDetectedAndOrientationRead() throws Exception {
    byte[] jpeg = withApp1Exif(plainJpeg(), orientationTiff(true, 6));
    assertThat(ImageOrientation.hasMetadata(jpeg)).isTrue();
    assertThat(ImageOrientation.orientation(jpeg)).isEqualTo(6);
  }

  @Test
  void bigEndianTiffIsAlsoUnderstood() throws Exception {
    byte[] jpeg = withApp1Exif(plainJpeg(), orientationTiff(false, 8));
    assertThat(ImageOrientation.orientation(jpeg)).isEqualTo(8);
  }

  @Test
  void pngExifChunkIsRead() throws Exception {
    byte[] png = pngWithExif(8, 8, orientationTiff(true, 6));
    // PNG orientaci neřeší marker walk (ten je jen pro JPEG) — čte ji knihovna.
    assertThat(ImageOrientation.hasMetadata(png)).isFalse();
    assertThat(ImageOrientation.orientation(png)).isEqualTo(6);
  }

  @Test
  void app13IptcCountsAsMetadataEvenWithoutOrientation() throws Exception {
    byte[] jpeg = withSegment(plainJpeg(), 0xED, concat("8BIM".getBytes(StandardCharsets.ISO_8859_1), new byte[]{4}));
    assertThat(ImageOrientation.hasMetadata(jpeg)).isTrue();
    assertThat(ImageOrientation.orientation(jpeg)).isEqualTo(1);
  }

  @Test
  void garbageAndTruncatedInputAreSafe() {
    assertThat(ImageOrientation.orientation(null)).isEqualTo(1);
    assertThat(ImageOrientation.orientation(new byte[0])).isEqualTo(1);
    assertThat(ImageOrientation.orientation("nic".getBytes(StandardCharsets.UTF_8))).isEqualTo(1);
    assertThat(ImageOrientation.hasMetadata(null)).isFalse();
    assertThat(ImageOrientation.hasMetadata("nic".getBytes(StandardCharsets.UTF_8))).isFalse();
    // SOI + zkrácený APP1 (délka mimo soubor) — nesmí shodit marker walk.
    byte[] truncated = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE1, 0x00, 0x40, 1, 2, 3};
    assertThat(ImageOrientation.hasMetadata(truncated)).isFalse();
  }
}