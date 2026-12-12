package br.com.nuvemcustomfields.service;

import br.com.nuvemcustomfields.entity.LivePreviewComposition.Area;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.Face;
import br.com.nuvemcustomfields.entity.LivePreviewComposition.PhotoPose;
import br.com.nuvemcustomfields.service.LivePreviewPurchases.Text;
import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.geom.AffineTransform;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.text.AttributedString;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

final class LivePreviewRaster {
    private static final int MAX_EDGE = 1024;
    private static final long MAX_SOURCE_PIXELS = 8_000_000;
    private static final Pattern GRAPHEME = Pattern.compile("\\X");

    record Raster(int width, int height, byte[] presentation, byte[] overlay) {}

    static Raster render(byte[] bytes, Face face, List<Text> answers) throws IOException {
        return render(bytes, face, answers, Map.of());
    }

    record PlacedPhoto(BufferedImage image, PhotoPose pose) {}

    static Raster render(byte[] bytes, Face face, List<Text> answers, Map<Integer, PlacedPhoto> photos) throws IOException {
        BufferedImage base = decode(bytes, false);
        int width = base.getWidth();
        int height = base.getHeight();
        var textByField = new HashMap<Long, String>();
        for (var answer : answers) textByField.put(answer.fieldId(), answer.value());

        var overlay = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var graphics = overlay.createGraphics();
        boolean hasOverlay = false;
        try {
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            for (int index = 0; index < face.areas().size(); index++) {
                var area = face.areas().get(index);
                if (area.photo() != null) {
                    var photo = photos.get(index);
                    if (photo != null) {
                        paintPhoto(graphics, width, height, area, photo);
                        hasOverlay = true;
                    }
                    continue;
                }
                String text = textByField.getOrDefault(area.fieldId(), "").strip();
                if (!text.isBlank()) {
                    paint(graphics, width, height, area, text);
                    hasOverlay = true;
                }
            }
        } finally {
            graphics.dispose();
        }

        graphics = base.createGraphics();
        try {
            graphics.drawImage(overlay, 0, 0, null);
        } finally {
            graphics.dispose();
        }
        return new Raster(width, height, png(base), hasOverlay ? png(overlay) : null);
    }

    static BufferedImage decodeBuyerImage(byte[] bytes) throws IOException {
        return decode(bytes, true);
    }

    private static BufferedImage decode(byte[] bytes, boolean buyerImage) throws IOException {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) throw new IOException("Unsupported catalog image");
            var reader = readers.next();
            try {
                if (buyerImage && !java.util.Set.of("JPEG", "PNG").contains(reader.getFormatName().toUpperCase(java.util.Locale.ROOT))) {
                    throw new IOException("Unsupported buyer image");
                }
                reader.setInput(input, true, true);
                int sourceWidth = reader.getWidth(0);
                int sourceHeight = reader.getHeight(0);
                long maxPixels = buyerImage ? BuyerFileValidator.MAX_IMAGE_PIXELS : MAX_SOURCE_PIXELS;
                if (sourceWidth <= 0 || sourceHeight <= 0 || (long) sourceWidth * sourceHeight > maxPixels) {
                    throw new IOException("Catalog image dimensions exceed limit");
                }
                int maxEdge = buyerImage ? 512 : MAX_EDGE;
                int sourceEdge = Math.max(sourceWidth, sourceHeight);
                double scale = Math.min(1, (double) maxEdge / sourceEdge);
                int width = Math.max(1, (int) Math.round(sourceWidth * scale));
                int height = Math.max(1, (int) Math.round(sourceHeight * scale));
                var base = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
                var graphics = base.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    var parameters = reader.getDefaultReadParam();
                    if (buyerImage && sourceEdge > maxEdge) {
                        int step = Math.max(1, sourceEdge / maxEdge);
                        parameters.setSourceSubsampling(step, step, 0, 0);
                    }
                    graphics.drawImage(reader.read(0, parameters), 0, 0, width, height, null);
                } finally {
                    graphics.dispose();
                }
                return base;
            } catch (RuntimeException malformed) {
                throw new IOException("Invalid catalog image", malformed);
            } finally {
                reader.dispose();
            }
        }
    }

    private static void paintPhoto(Graphics2D canvas, int width, int height, Area area, PlacedPhoto photo) {
        double x = width * area.left() / 100.0;
        double y = height * area.top() / 100.0;
        double w = width * area.width() / 100.0;
        double h = height * area.height() / 100.0;
        var pose = photo.pose();
        var image = photo.image();
        double sx = w / image.getWidth();
        double sy = h / image.getHeight();
        double scale = (pose.crop() ? Math.max(sx, sy) : Math.min(sx, sy)) * pose.zoom() / 100;
        var graphics = (Graphics2D) canvas.create();
        try {
            graphics.clip(new Rectangle2D.Double(x, y, w, h));
            var transform = new AffineTransform();
            transform.translate(x + w * (.5 + pose.x() / 100.0), y + h * (.5 + pose.y() / 100.0));
            transform.rotate(Math.toRadians(pose.rotation()));
            transform.scale(scale, scale);
            transform.translate(-image.getWidth() / 2.0, -image.getHeight() / 2.0);
            graphics.drawImage(image, transform, null);
        } finally {
            graphics.dispose();
        }
    }

    private static void paint(Graphics2D canvas, int width, int height, Area area, String value) {
        double x = width * area.left() / 100.0;
        double y = height * area.top() / 100.0;
        double w = width * area.width() / 100.0;
        double h = height * area.height() / 100.0;
        String family = switch (area.font()) {
            case SANS -> Font.SANS_SERIF;
            case SERIF -> Font.SERIF;
            case MONO -> Font.MONOSPACED;
        };
        // Scale the storefront's minimum legibility size from its 360 px preview to the export.
        double size = area.curve() != 0 ? area.size()
                : Math.min(area.size(), Math.min(area.width() * 1.35 / Math.max(2, value.codePointCount(0, value.length())),
                        area.height() / 2.0));
        var font = new Font(family, Font.BOLD, 1).deriveFont((float) (width * Math.max(8.0 / 360, size / 100)));
        var graphics = (Graphics2D) canvas.create();
        try {
            graphics.clip(new Rectangle2D.Double(x, y, w, h));
            graphics.translate(x, y);
            graphics.rotate(Math.toRadians(area.rotation()), w / 2, h / 2);
            graphics.setColor(Color.decode(area.color()));
            if (area.curve() == 0) paintLines(graphics, area, value, font, w, h);
            else paintCurve(graphics, area, value, font, w, h);
        } finally {
            graphics.dispose();
        }
    }

    private static void paintLines(Graphics2D graphics, Area area, String value, Font font, double width, double height) {
        String normalized = value.replaceAll("[\\t\\n\\r ]+", " ");
        var styled = new AttributedString(normalized);
        styled.addAttribute(TextAttribute.FONT, font);
        var lines = new LineBreakMeasurer(styled.getIterator(), graphics.getFontRenderContext());
        var visible = new ArrayList<TextLayout>();
        float step = font.getSize2D();
        while (lines.getPosition() < normalized.length() && visible.size() * step < height + step) {
            visible.add(lines.nextLayout((float) width));
        }
        float center = (float) Math.max(step / 2, (height - (visible.size() - 1) * step) / 2);
        for (var line : visible) {
            line.draw(graphics, (float) alignedStart(area, width, line.getAdvance()),
                    center + (line.getAscent() - line.getDescent()) / 2);
            center += step;
        }
    }

    private static void paintCurve(Graphics2D graphics, Area area, String value, Font font, double w, double h) {
        var glyphs = GRAPHEME.matcher(value).results().map(match -> match.group()).toList();
        int capacity = Math.max(2, Math.min(72, (int) (area.width() * 1.7 / area.size())));
        boolean truncated = glyphs.size() > capacity;
        int count = Math.min(glyphs.size(), capacity);
        double arcWidthPercent = Math.min(100, count * area.size() * 65.0 / area.width());
        double arcWidth = w * arcWidthPercent / 100;
        double start = alignedStart(area, w, arcWidth);
        for (int index = 0; index < count; index++) {
            String glyph = truncated && index == count - 1 ? "…" : glyphs.get(index);
            double t = (index + 0.5) / count;
            double y = h * (0.5 + area.curve() / 100.0 * (0.5 - 4 * t * (1 - t)));
            var layout = new TextLayout(glyph, font, graphics.getFontRenderContext());
            var rotated = (Graphics2D) graphics.create();
            try {
                rotated.translate(start + t * arcWidth, y);
                rotated.rotate(curveAngle(area, t, arcWidthPercent));
                layout.draw(rotated, -layout.getAdvance() / 2, (layout.getAscent() - layout.getDescent()) / 2);
            } finally {
                rotated.dispose();
            }
        }
    }

    static double curveAngle(Area area, double position, double arcWidthPercent) {
        // Follow the storefront angles in percentage coordinates, including on rectangular faces.
        return Math.atan((8 * position - 4) * area.curve() * area.height() / (area.width() * arcWidthPercent));
    }

    private static double alignedStart(Area area, double available, double used) {
        return switch (area.alignment()) {
            case START -> 0;
            case CENTER -> (available - used) / 2;
            case END -> available - used;
        };
    }

    static byte[] png(BufferedImage image) throws IOException {
        var bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", bytes)) throw new IOException("PNG encoder unavailable");
        return bytes.toByteArray();
    }
}
