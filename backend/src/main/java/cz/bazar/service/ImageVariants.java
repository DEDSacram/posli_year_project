package cz.bazar.service;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Odvozené velikosti fotek inzerátu (thumb/medium) z Dekódovaných pixelů.
 *
 * Velikosti odpovídají použití na frontendu: thumb pro karty ve vyhledávání,
 * medium pro hlavní fotku inzerátu, full (originál po stripMetadata) pro
 * otevřenou fotku. Výstup je vždy JPEG (i z PNG zdroje) — alfa se překreslí
 * na bílo a metadata se nepřenášejí.
 */
public final class ImageVariants {

  /** Delší strana thumbnailu pro karty inzerátů. */
  public static final int THUMB_MAX_SIDE = 320;
  public static final float THUMB_QUALITY = 0.7f;

  /** Delší strana střední fotky (detail inzerátu). */
  public static final int MEDIUM_MAX_SIDE = 1280;
  public static final float MEDIUM_QUALITY = 0.78f;

  private ImageVariants() {
  }

  /** Thumbnail (320 px, JPEG). */
  public static byte[] thumb(BufferedImage src) throws IOException {
    return jpeg(src, THUMB_MAX_SIDE, THUMB_QUALITY);
  }

  /** Střední fotka (1280 px, JPEG). */
  public static byte[] medium(BufferedImage src) throws IOException {
    return jpeg(src, MEDIUM_MAX_SIDE, MEDIUM_QUALITY);
  }

  /**
   *JPEG variantu o délce delší strany maxSide (nikdy nezvětšuje), zakódovanou
   * s danou kvalitou. Průhledná pozadí se překreslí na bílo (JPEG alfa nemá).
   */
  static byte[] jpeg(BufferedImage src, int maxSide, float quality) throws IOException {
    BufferedImage scaled = scale(src, maxSide);
    try {
      ByteArrayOutputStream out = new ByteArrayOutputStream(64 * 1024);
      ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
      try (ImageOutputStream ios = ImageIO.createImageOutputStream(out)) {
        writer.setOutput(ios);
        ImageWriteParam param = writer.getDefaultWriteParam();
        if (param.canWriteCompressed()) {
          param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
          param.setCompressionQuality(quality);
        }
        writer.write(null, new IIOImage(scaled, null, null), param);
      } finally {
        writer.dispose();
      }
      return out.toByteArray();
    } finally {
      if (scaled != src) scaled.flush();
    }
  }

  /**
   * Zmenší na maxSide delší strany s zachováním poměnu; nikdy nezvětšuje.
   * Výsledek má vždy bílé pozadí bez alfa kanálu (iWhen se zdroj nemění).
   */
  static BufferedImage scale(BufferedImage src, int maxSide) {
    int w = src.getWidth();
    int h = src.getHeight();
    boolean hasAlpha = src.getColorModel().hasAlpha();
    int longest = Math.max(w, h);
    boolean resize = longest > maxSide;
    if (!resize && !hasAlpha) return src;
    int tw = w;
    int th = h;
    if (resize) {
      double s = (double) maxSide / longest;
      tw = Math.max(1, (int) Math.round(w * s));
      th = Math.max(1, (int) Math.round(h * s));
    }
    BufferedImage dst = new BufferedImage(tw, th, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = dst.createGraphics();
    try {
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, tw, th);
      g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
      g.drawImage(src, 0, 0, tw, th, null);
    } finally {
      g.dispose();
    }
    return dst;
  }
}
