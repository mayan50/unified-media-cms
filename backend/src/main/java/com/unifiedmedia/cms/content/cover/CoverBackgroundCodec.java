package com.unifiedmedia.cms.content.cover;

import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;

/** Upload-only image boundary. No user paths/URLs, metadata retention or unbounded pixel decoding. */
public final class CoverBackgroundCodec {
    public static final int MAX_UPLOAD_BYTES = 12 * 1024 * 1024;
    public static final long MAX_PIXELS = 24_000_000;
    public static final int MAX_EDGE = 16_000;

    private CoverBackgroundCodec() {}

    /** Normalized immutable PNG; the caller persists it through managed-resource ownership. */
    public record Prepared(byte[] png, String hash, int sourceWidth, int sourceHeight) {
        public Prepared { png = png.clone(); }
        @Override public byte[] png() { return png.clone(); }
        @Override public String toString() { return "PreparedCoverBackground{image=***}"; }
    }

    /** Read a persisted normalized image, fail closed on corruption before allocating pixels.
     * The returned image belongs to the caller and must be flushed after rendering.
     */
    public static BufferedImage readNormalized(byte[] png, String expectedHash) {
        if (png == null || png.length == 0 || png.length > MAX_UPLOAD_BYTES
                || expectedHash == null || !expectedHash.matches("[0-9a-f]{64}"))
            throw new IllegalArgumentException("背景资源校验信息不完整");
        ImageReader reader = null;
        try {
            String actual = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(png));
            if (!expectedHash.equals(actual)) throw new IllegalArgumentException("背景资源内容已损坏");
            try (var input = new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(png))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new IllegalArgumentException("背景资源无法读取");
                reader = readers.next();
                reader.setInput(input, true, true);
                if (!"png".equalsIgnoreCase(reader.getFormatName())
                        || !((reader.getWidth(0) == BookCoverRenderer.WIDTH && reader.getHeight(0) == BookCoverRenderer.HEIGHT)
                            || (reader.getWidth(0) == 600 && reader.getHeight(0) == 840)))
                    throw new IllegalArgumentException("背景资源不是已保存的标准图片");
                BufferedImage image = reader.read(0);
                if (image == null) throw new IllegalArgumentException("背景资源无法完整读取");
                return image;
            }
        } catch (IOException failure) {
            throw new IllegalArgumentException("背景资源损坏或无法读取");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("背景图片校验不可用");
        } finally { if (reader != null) reader.dispose(); }
    }

    /** The caller owns the upload stream. Only the bounded in-memory image stream is closed here. */
    public static Prepared prepare(InputStream upload) {
        if (upload == null) throw new IllegalArgumentException("请选择背景图片");
        ImageReader reader = null;
        try {
            byte[] bytes = upload.readNBytes(MAX_UPLOAD_BYTES + 1);
            if (bytes.length == 0 || bytes.length > MAX_UPLOAD_BYTES)
                throw new IllegalArgumentException("背景图片为空或超过12MB");
            // Avoid ImageIO's global disk-cache policy for untrusted uploads.
            try (var input = new javax.imageio.stream.MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
                var readers = ImageIO.getImageReaders(input);
                if (!readers.hasNext()) throw new IllegalArgumentException("背景图片仅支持PNG或JPEG");
                reader = readers.next();
                String format = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (!format.equals("png") && !format.equals("jpeg") && !format.equals("jpg"))
                    throw new IllegalArgumentException("背景图片仅支持PNG或JPEG");
                reader.setInput(input, true, true);
                int width = reader.getWidth(0), height = reader.getHeight(0);
                if (width <= 0 || height <= 0 || width > MAX_EDGE || height > MAX_EDGE
                        || (long) width * height > MAX_PIXELS)
                    throw new IllegalArgumentException("背景图片尺寸过大，请使用2400万像素以内的图片");
                BufferedImage original = reader.read(0);
                if (original == null || original.getWidth() != width || original.getHeight() != height)
                    throw new IllegalArgumentException("背景图片无法完整读取");
                var normalized = new BufferedImage(BookCoverRenderer.WIDTH, BookCoverRenderer.HEIGHT,
                        BufferedImage.TYPE_INT_ARGB);
                var graphics = normalized.createGraphics();
                try {
                    graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION,
                            RenderingHints.VALUE_INTERPOLATION_BICUBIC);
                    // Center crop to the cover aspect ratio; the bounded upload is never stored as a path.
                    double ratio = (double) normalized.getWidth() / normalized.getHeight();
                    int croppedWidth = width, croppedHeight = height;
                    if ((double) width / height > ratio) croppedWidth = Math.max(1, (int) Math.round(height * ratio));
                    else croppedHeight = Math.max(1, (int) Math.round(width / ratio));
                    int left = (width - croppedWidth) / 2, top = (height - croppedHeight) / 2;
                    graphics.drawImage(original, 0, 0, normalized.getWidth(), normalized.getHeight(),
                            left, top, left + croppedWidth, top + croppedHeight, null);
                } finally { graphics.dispose(); original.flush(); }
                var output = new ByteArrayOutputStream();
                try {
                    if (!ImageIO.write(normalized, "png", output))
                        throw new IllegalStateException("背景图片编码不可用");
                } finally { normalized.flush(); }
                byte[] png = output.toByteArray();
                return new Prepared(png, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(png)),
                        width, height);
            }
        } catch (IOException failure) {
            throw new IllegalArgumentException("背景图片损坏或无法读取，请重新选择图片");
        } catch (NoSuchAlgorithmException unavailable) {
            throw new IllegalStateException("背景图片校验不可用");
        } finally { if (reader != null) reader.dispose(); }
    }
}
