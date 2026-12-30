package cz.bazar.service;

import com.drew.imaging.ImageMetadataReader;
import com.drew.metadata.Directory;
import com.drew.metadata.Metadata;
import com.drew.metadata.exif.ExifDirectoryBase;
import com.drew.metadata.exif.ExifIFD0Directory;
import com.drew.metadata.exif.ExifSubIFDDirectory;

import java.io.ByteArrayInputStream;

/**
 * EXIF orientace a detekce metadat pro rozhodování o překódování uploadu.
 *
 * Orientaci čte metadata-extractor (JPEG APP1/Exif, PNG eXIf chunk, WebP EXIF
 * chunk — endianitu i poškozené struktury vyřeší za nás); výchozí hodnota je 1
 * (bez orientace). Detekci „čistého" JPEG (bez segmentů s daty, které není
 * bezpečné ponechat) dělá lehký průchod JPEG markery — APP1 (Exif/XMP) a
 * APP13 (IPTC); kanvas/Bitmap.compress žádné takový segment nevyrábějí, takže
 * jejich výstup lze uložit bez překódování.
 */
final class ImageOrientation {

  private ImageOrientation() {
  }

  /**
   * EXIF orientace z libovolného podporovaného formátu (JPEG/PNG/WebP);
   * 1–8, výchozí 1 při chybějících nebo nečitelných metadatech.
   */
  static int orientation(byte[] bytes) {
    if (bytes == null || bytes.length == 0) return 1;
    try {
      Metadata metadata = ImageMetadataReader.readMetadata(new ByteArrayInputStream(bytes));
      // Orientace bydlí v ExifSubIFD; u nekonvencních souborů zkontrolujeme i IFD0.
      for (Directory dir : new Directory[]{
          metadata.getFirstDirectoryOfType(ExifSubIFDDirectory.class),
          metadata.getFirstDirectoryOfType(ExifIFD0Directory.class)}) {
        if (dir == null || !dir.containsTag(ExifDirectoryBase.TAG_ORIENTATION)) continue;
        Integer value = dir.getInteger(ExifDirectoryBase.TAG_ORIENTATION);
        if (value != null && value >= 1 && value <= 8) return value;
      }
    } catch (Exception ignored) {
      // Neznámý či poškozený obsah — bereme jako bez orientace; platnost
      // obrázku a tak ověřuje ImageIO při dekódování.
    }
    return 1;
  }

  /**
   * True, když JPEG obsahuje segmenty s daty, které není bezpečné ponechat
   * (APP1 = Exif/XMP, APP13 = IPTC). Čistý JPEG z kanvasu/Bitmap.compress
   * žádný takový segment nemá, takže upload takového souboru lze uložit
   * bez překódování.
   */
  static boolean hasMetadata(byte[] jpeg) {
    if (!validJpegHeader(jpeg)) return false;
    boolean[] found = {false};
    walkMarkers(jpeg, (marker, segment, length) -> {
      if (marker == 0xE1 || marker == 0xED) {
        found[0] = true;
        return false;
      }
      return true;
    });
    return found[0];
  }

  /**
   * Chodí po JPEG segmentech; pro každý s délkou volá handler se začátkem
   * payloadu (za polem délky) a délkou payloadu. Handler vrací false = stop.
   */
private static void walkMarkers(byte[] jpeg, MarkerHandler handler) {
    int pos = 2;
    while (pos + 4 <= jpeg.length) {
      if ((jpeg[pos] & 0xFF) != 0xFF) return;
      while (pos < jpeg.length && (jpeg[pos] & 0xFF) == 0xFF) pos++;
      if (pos >= jpeg.length) return;
      int marker = jpeg[pos++] & 0xFF;
      if (marker == 0xD9 || marker == 0xDA) return; // EOI / start scanu
      if (marker == 0x01 || (marker >= 0xD0 && marker <= 0xD8)) continue; // bez délky
      if (pos + 2 > jpeg.length) return;
      int len = ((jpeg[pos] & 0xFF) << 8) | (jpeg[pos + 1] & 0xFF);
      if (len < 2 || pos + len > jpeg.length) return;
      if (!handler.handle(marker, pos + 2, len - 2)) return;
      pos += len;
    }
  }

  private interface MarkerHandler {
    boolean handle(int marker, int segment, int length);
  }

  private static boolean validJpegHeader(byte[] b) {
    return b != null && b.length >= 4
        && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8;
  }
}