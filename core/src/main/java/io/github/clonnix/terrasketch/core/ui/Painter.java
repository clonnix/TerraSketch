package io.github.clonnix.terrasketch.core.ui;

import io.github.clonnix.terrasketch.core.view.Frame;

import java.awt.AlphaComposite;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Font;
import java.awt.FontFormatException;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.Shape;
import java.awt.font.FontRenderContext;
import java.awt.geom.AffineTransform;
import java.awt.geom.Ellipse2D;
import java.awt.geom.Path2D;
import java.awt.geom.Rectangle2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferInt;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** Draws on a transparent picture, in units that are the same size on every screen. */
final class Painter {
    static final int PANEL = 0xF515191A;
    static final int FIELD = 0xFF23292A;
    static final int HOVER = 0xFF30393A;
    static final int LINE = 0xFF343C3D;
    static final int TEXT = 0xFFF3F5F1;
    static final int MUTED = 0xFFA5AFAC;
    static final int ACCENT = 0xFFFF7A4D;
    static final int ON_ACCENT = 0xFF1B0D07;
    static final int GOOD = 0xFF8FD46B;
    static final int WATER = 0xFF6FB4FF;
    static final int WHITE = 0xFFFFFFFF;
    static final int DARK = 0xFF15191A;

    private static final FontRenderContext MEASURE = new FontRenderContext(null, true, true);
    private static final Map<Weight, Font> FILES = new EnumMap<>(Weight.class);
    private static final Map<Typeface, Font> FONTS = new HashMap<>();

    private final BufferedImage image;
    private final Graphics2D graphics;

    /** @param scale pixels per unit */
    Painter(int width, int height, double scale) {
        this.image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        this.graphics = this.image.createGraphics();
        this.graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        this.graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
        this.graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS, RenderingHints.VALUE_FRACTIONALMETRICS_ON);
        this.graphics.setRenderingHint(RenderingHints.KEY_STROKE_CONTROL, RenderingHints.VALUE_STROKE_PURE);
        this.graphics.scale(scale, scale);
    }

    int width() {
        return this.image.getWidth();
    }

    int height() {
        return this.image.getHeight();
    }

    void clear() {
        Arrays.fill(((DataBufferInt) this.image.getRaster().getDataBuffer()).getData(), 0);
    }

    /** The picture itself, not a copy. */
    Frame frame() {
        return new Frame(((DataBufferInt) this.image.getRaster().getDataBuffer()).getData(), this.width(), this.height());
    }

    void close() {
        this.graphics.dispose();
    }

    private static Font font(Weight weight, double size) {
        return FONTS.computeIfAbsent(new Typeface(weight, size), key -> file(weight).deriveFont((float) size));
    }

    private static Font file(Weight weight) {
        return FILES.computeIfAbsent(weight, key -> {
            try (InputStream stream = Painter.class.getResourceAsStream("/terrasketch/ui/" + key.name().toLowerCase(Locale.ROOT) + ".ttf")) {
                return Font.createFont(Font.TRUETYPE_FONT, stream);
            } catch (IOException | FontFormatException error) {
                throw new IllegalStateException("The font is missing", error);
            }
        });
    }

    static double textWidth(String text, double size, Weight weight) {
        return text.isEmpty() ? 0.0 : usable(font(weight, size), text).getStringBounds(text, MEASURE).getWidth();
    }

    /** Languages that the font does not know are drawn with whatever the computer has. */
    private static Font usable(Font font, String text) {
        return font.canDisplayUpTo(text) < 0 ? font : new Font(Font.SANS_SERIF, Font.PLAIN, 1).deriveFont(font.getSize2D());
    }

    /** @param middle the vertical middle of the letters */
    void text(String text, double x, double middle, double size, Weight weight, int color) {
        this.graphics.setColor(new Color(color, true));
        this.graphics.setFont(usable(font(weight, size), text));
        this.graphics.drawString(text, (float) x, (float) (middle + size * 0.35));
    }

    void centered(String text, double middleX, double middle, double size, Weight weight, int color) {
        this.text(text, middleX - textWidth(text, size, weight) / 2.0, middle, size, weight, color);
    }

    void right(String text, double end, double middle, double size, Weight weight, int color) {
        this.text(text, end - textWidth(text, size, weight), middle, size, weight, color);
    }

    /** Shortens the text with dots if there is not enough room. */
    static String fit(String text, double size, Weight weight, double room) {
        if (textWidth(text, size, weight) <= room) {
            return text;
        }

        String shorter = text;

        while (!shorter.isEmpty() && textWidth(shorter + "...", size, weight) > room) {
            shorter = shorter.substring(0, shorter.length() - 1);
        }

        return shorter.strip() + "...";
    }

    void box(double x, double y, double width, double height, double radius, int color) {
        this.fill(new RoundRectangle2D.Double(x, y, width, height, radius * 2.0, radius * 2.0), color);
    }

    void outline(double x, double y, double width, double height, double radius, double thickness, int color) {
        this.stroke(new RoundRectangle2D.Double(x, y, width, height, radius * 2.0, radius * 2.0), thickness, color, false);
    }

    /** A box with a soft shadow. */
    void panel(double x, double y, double width, double height) {
        // Only around the panel, because filling it several times is slow.
        for (int i = 0; i < 6; i++) {
            this.outline(x - i * 1.5, y - i * 1.5 + 3.0, width + i * 3.0, height + i * 3.0, 14.0 + i * 1.5, 3.0, 0x24 - i * 6 << 24);
        }

        this.box(x, y, width, height, 14.0, PANEL);
    }

    /** Makes a hole, so the 3D view behind this picture can be seen. */
    void hole(double x, double y, double width, double height, double radius) {
        var before = this.graphics.getComposite();
        this.graphics.setComposite(AlphaComposite.DstOut);
        this.box(x, y, width, height, radius, 0xFF000000);
        this.graphics.setComposite(before);
    }

    void circle(double x, double y, double radius, int color) {
        this.fill(new Ellipse2D.Double(x - radius, y - radius, radius * 2.0, radius * 2.0), color);
    }

    void ring(double x, double y, double radius, double thickness, int color, boolean dashed) {
        this.stroke(new Ellipse2D.Double(x - radius, y - radius, radius * 2.0, radius * 2.0), thickness, color, dashed);
    }

    void line(double[][] points, double thickness, int color, boolean dashed) {
        this.stroke(path(points, false), thickness, color, dashed);
    }

    void area(double[][] points, int color) {
        this.fill(path(points, true), color);
    }

    private static Path2D path(double[][] points, boolean closed) {
        Path2D path = new Path2D.Double();
        path.moveTo(points[0][0], points[0][1]);

        for (double[] point : points) {
            path.lineTo(point[0], point[1]);
        }

        if (closed) {
            path.closePath();
        }

        return path;
    }

    void icon(Icons icon, double x, double y, double size, int color) {
        AffineTransform place = AffineTransform.getTranslateInstance(x, y);
        place.scale(size / 24.0, size / 24.0);
        this.stroke(place.createTransformedShape(icon.path()), size / 12.0, color, false);
    }

    private void fill(Shape shape, int color) {
        this.graphics.setColor(new Color(color, true));
        this.graphics.fill(shape);
    }

    private void stroke(Shape shape, double thickness, int color, boolean dashed) {
        this.graphics.setColor(new Color(color, true));
        this.graphics.setStroke(new BasicStroke((float) thickness, BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND, 10.0F,
                dashed ? new float[]{8.0F, 9.0F} : null, 0.0F));
        this.graphics.draw(shape);
    }

    void clip(double x, double y, double width, double height) {
        this.graphics.setClip(new Rectangle2D.Double(x, y, width, height));
    }

    void unclip() {
        this.graphics.setClip(null);
    }

    enum Weight {
        REGULAR,
        MEDIUM,
        SEMIBOLD,
        BOLD
    }

    private record Typeface(Weight weight, double size) {
    }
}
