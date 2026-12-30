package cz.bazar.service;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.AffineTransform;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Kanonické velikosti fotek inzerátu (full/thumb/medium) z dekódovaných pixelů.
 *
 * Server vždy ukládá plnou fotku jako JPEG s delší stranou max {@link #FULL_MAX_SIDE}
 * (stejný limit, jaký klienti aplikují před uploadem) a z téhož dekódovaného
 * obrázku odvozuje thumb/medium. Výstup je vždy JPEG (i z PNG/WebP zdroje) —
 * alfa se překreslí na bílo a metadata se nepřenášejí.
 */
public final class ImageVariants {

  /** Delší strana thumbnailu pro karty inzerátů. */
  public static final int THUMB_MAX_SIDE = 320;
  public static final float THUMB_QUALITY = 0.7f;

  /** Delší strana střední fotky (detail inzerátu). */
  public static final int MEDIUM_MAX_SIDE = 1280;
  public static final float MEDIUM_QUALITY = 0.78f;

  /** Delší strana plné fotky — kanonický strop vynucený serverem. */
  public static final int FULL_MAX_SIDE = 2048;
  public static final float FULL_QUALITY = 0.9f;

  private ImageVariants() {
  }

  /** Plná fotka (max 2048 px, JPEG, vysoká kvalita). */
  public static byte[] full(BufferedImage src) throws IOException {
    return jpeg(src, FULL_MAX_SIDE, FULL_QUALITY);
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

  /** Cílové rozměry po zmenšení na maxSide delší strany; zachová poměr, nezvětšuje. */
  public static int[] fitDimensions(int w, int h, int maxSide) {
    if (w <= 0 || h <= 0) return new int[]{w, h};
    int longest = Math.max(w, h);
    if (longest <= maxSide) return new int[]{w, h};
    double s = (double) maxSide / longest;
    return new int[]{
        Math.max(1, (int) Math.round(w * s)),
        Math.max(1, (int) Math.round(h * s)),
    };
  }

  /** Zda se obrázek vejde do maxSide delší strany (není co škálovat). */
  public static boolean fitsIn(int w, int h, int maxSide) {
    return w > 0 && h > 0 && Math.max(w, h) <= maxSide;
  }

  /**
   * Aplikuje EXIF orientaci do pixelů (1 = beze změny, 2–8 = zrcadlení/otočení).
   * Rozměry se u hodnot 5–8 prohodí. Výsledek už nepotřebuje orientaci z metadat.
   */
  public static BufferedImage orient(BufferedImage src, int orientation) {
    if (orientation < 2 || orientation > 8) return src;
    int w = src.getWidth();
    int h = src.getHeight();
    boolean swap = orientation >= 5;
    int dw = swap ? h : w;
    int dh = swap ? w : h;
    double m00, m01, m02, m10, m11, m12;
    switch (orientation) {
      case 2 -> { m00 = -1; m01 = 0; m02 = w; m10 = 0; m11 = 1; m12 = 0; }
      case 3 -> { m00 = -1; m01 = 0; m02 = w; m10 = 0; m11 = -1; m12 = h; }
      case 4 -> { m00 = 1; m01 = 0; m02 = 0; m10 = 0; m11 = -1; m12 = h; }
      case 5 -> { m00 = 0; m01 = 1; m02 = 0; m10 = 1; m11 = 0; m12 = 0; }
      case 6 -> { m00 = 0; m01 = -1; m02 = h; m10 = 1; m11 = 0; m12 = 0; }
      case 7 -> { m00 = 0; m01 = -1; m02 = h; m10 = -1; m11 = 0; m12 = w; }
      default -> { m00 = 0; m01 = 1; m02 = 0; m10 = -1; m11 = 0; m12 = w; }
    }
    int type = src.getColorModel().hasAlpha()
        ? BufferedImage.TYPE_INT_ARGB : BufferedImage.TYPE_INT_RGB;
    BufferedImage dst = new BufferedImage(dw, dh, type);
    Graphics2D g = dst.createGraphics();
    try {
      g.setTransform(new AffineTransform(m00, m10, m01, m11, m02, m12));
      g.drawImage(src, 0, 0, null);
    } finally {
      g.dispose();
    }
    return dst;
  }

  /**
   * Zmenší na maxSide delší strany s zachováním poměnu; nikdy nezvětšuje.
   * Výsledek má vždy bílé pozadí bez alfa kanálu (i když se zdroj nemění).
   */
  static BufferedImage scale(BufferedImage src, int maxSide) {
    int w = src.getWidth();
    int h = src.getHeight();
    boolean hasAlpha = src.getColorModel().hasAlpha();
    int[] target = fitDimensions(w, h, maxSide);
    boolean resize = target[0] != w || target[1] != h;
    if (!resize && !hasAlpha) return src;
    int tw = target[0];
    int th = target[1];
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
