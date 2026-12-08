package com.unifiedmedia.cms.content.cover;

import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.*;
import java.nio.ByteBuffer;
import java.util.zip.CRC32;
import static org.assertj.core.api.Assertions.*;

class CoverBackgroundCodecTest {
    private static byte[] image(String format) throws IOException {
        var image = new BufferedImage(80, 50, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        try { graphics.setColor(Color.BLUE); graphics.fillRect(0, 0, 80, 50); }
        finally { graphics.dispose(); }
        var output = new ByteArrayOutputStream();
        assertThat(ImageIO.write(image, format, output)).isTrue();
        return output.toByteArray();
    }

    @Test void pngAndJpegNormalizeToStableCoverDimensions() throws Exception {
        for (String format : new String[]{"png", "jpeg"}) {
            byte[] input = image(format);
            var first = CoverBackgroundCodec.prepare(new ByteArrayInputStream(input));
            var second = CoverBackgroundCodec.prepare(new ByteArrayInputStream(input));
            assertThat(first.hash()).matches("[0-9a-f]{64}").isEqualTo(second.hash());
            assertThat(first.sourceWidth()).isEqualTo(80);
            assertThat(first.sourceHeight()).isEqualTo(50);
            var normalized = ImageIO.read(new ByteArrayInputStream(first.png()));
            assertThat(normalized.getWidth()).isEqualTo(BookCoverRenderer.WIDTH);
            assertThat(normalized.getHeight()).isEqualTo(BookCoverRenderer.HEIGHT);
            assertThat(new Color(normalized.getRGB(300, 420), true).getBlue()).isGreaterThan(240);
            assertThat(ImageIO.read(new ByteArrayInputStream(input)).getWidth()).isEqualTo(80);
        }
    }

    @Test void preparedBytesAreDefensivelyCopied() throws Exception {
        var prepared = CoverBackgroundCodec.prepare(new ByteArrayInputStream(image("png")));
        byte[] changed = prepared.png(); changed[0] = 0;
        assertThat(prepared.png()[0]).isEqualTo((byte) 0x89);
        assertThat(prepared.toString()).isEqualTo("PreparedCoverBackground{image=***}");
    }

    @Test void rejectsUnknownFormatsAndCorruptPictures() throws Exception {
        for (byte[] invalid : new byte[][]{new byte[0], "not an image".getBytes(), image("gif"),
                java.util.Arrays.copyOf(image("png"), 40)}) {
            assertThatThrownBy(() -> CoverBackgroundCodec.prepare(new ByteArrayInputStream(invalid)))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }

    @Test void oversizedHeaderIsRejectedBeforePixelAllocation() throws Exception {
        byte[] png = image("png");
        ByteBuffer.wrap(png).putInt(16, 100_000).putInt(20, 100_000);
        var crc = new CRC32(); crc.update(png, 12, 17);
        ByteBuffer.wrap(png).putInt(29, (int) crc.getValue());
        assertThatThrownBy(() -> CoverBackgroundCodec.prepare(new ByteArrayInputStream(png)))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("尺寸过大");
    }

    @Test void extremelyWideImageStillProducesBoundedOutput() throws Exception {
        var image = new BufferedImage(16_000, 1, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(8_000, 0, Color.RED.getRGB());
        var output = new ByteArrayOutputStream();
        assertThat(ImageIO.write(image, "png", output)).isTrue();
        var prepared = CoverBackgroundCodec.prepare(new ByteArrayInputStream(output.toByteArray()));
        assertThat(prepared.png().length).isLessThan(100_000);
        assertThat(ImageIO.read(new ByteArrayInputStream(prepared.png())).getWidth()).isEqualTo(1200);
    }

    @Test void capsUploadReadAndDoesNotCloseCallerStream() {
        class Upload extends InputStream {
            int reads; boolean closed;
            @Override public int read() { reads++; return 0; }
            @Override public int read(byte[] bytes, int offset, int length) {
                java.util.Arrays.fill(bytes, offset, offset + length, (byte) 0); reads += length; return length;
            }
            @Override public void close() { closed = true; }
        }
        var input = new Upload();
        assertThatThrownBy(() -> CoverBackgroundCodec.prepare(input)).hasMessageContaining("12MB");
        assertThat(input.reads).isEqualTo(CoverBackgroundCodec.MAX_UPLOAD_BYTES + 1);
        assertThat(input.closed).isFalse();
    }

    @Test void normalizedReadChecksHashAndDimensionsWithoutReprocessing() throws Exception {
        var prepared = CoverBackgroundCodec.prepare(new ByteArrayInputStream(image("png")));
        var decoded = CoverBackgroundCodec.readNormalized(prepared.png(), prepared.hash());
        try {
            assertThat(decoded.getWidth()).isEqualTo(1200);
            assertThat(decoded.getHeight()).isEqualTo(1680);
            assertThat(decoded.getRGB(300, 420)).isEqualTo(Color.BLUE.getRGB());
        } finally { decoded.flush(); }
        byte[] changed = prepared.png(); changed[changed.length - 1] ^= 1;
        assertThatThrownBy(() -> CoverBackgroundCodec.readNormalized(changed, prepared.hash()))
                .hasMessageContaining("损坏");
        byte[] original = image("png");
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(original));
        assertThatThrownBy(() -> CoverBackgroundCodec.readNormalized(original, hash))
                .hasMessageContaining("标准图片");
    }

    @Test void normalizedReadRejectsOversizedHeaderEvenWithMatchingHash() throws Exception {
        byte[] png = image("png");
        ByteBuffer.wrap(png).putInt(16, 100_000).putInt(20, 100_000);
        var crc = new CRC32(); crc.update(png, 12, 17);
        ByteBuffer.wrap(png).putInt(29, (int) crc.getValue());
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(png));
        assertThatThrownBy(() -> CoverBackgroundCodec.readNormalized(png, hash))
                .hasMessageContaining("标准图片");
        assertThatThrownBy(() -> CoverBackgroundCodec.readNormalized(new byte[CoverBackgroundCodec.MAX_UPLOAD_BYTES + 1], hash))
                .hasMessageContaining("校验信息");
        assertThatThrownBy(() -> CoverBackgroundCodec.readNormalized(png, null))
                .hasMessageContaining("校验信息");
    }

    @Test void matchingHashDoesNotMakeTruncatedOrNonPngDataReadable() throws Exception {
        var normalized = CoverBackgroundCodec.prepare(new ByteArrayInputStream(image("png"))).png();
        byte[] truncated = java.util.Arrays.copyOf(normalized, 40);
        String hash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(truncated));
        assertThatThrownBy(() -> CoverBackgroundCodec.readNormalized(truncated, hash))
                .isInstanceOf(IllegalArgumentException.class);
        var sized = new BufferedImage(600, 840, BufferedImage.TYPE_INT_RGB);
        var bytes = new ByteArrayOutputStream();
        assertThat(ImageIO.write(sized, "jpeg", bytes)).isTrue(); sized.flush();
        byte[] jpeg = bytes.toByteArray();
        String jpegHash = java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(jpeg));
        assertThatThrownBy(() -> CoverBackgroundCodec.readNormalized(jpeg, jpegHash))
                .hasMessageContaining("标准图片");
    }

    @Test void legacyNormalizedBackgroundStillReadableWithoutChangingBytes() throws Exception {
        var old=new BufferedImage(600,840,BufferedImage.TYPE_INT_RGB);
        var output=new ByteArrayOutputStream();
        ImageIO.write(old,"png",output);old.flush();
        byte[] bytes=output.toByteArray();
        var hash=java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        var decoded=CoverBackgroundCodec.readNormalized(bytes,hash);
        assertThat(decoded.getWidth()).isEqualTo(600);assertThat(decoded.getHeight()).isEqualTo(840);decoded.flush();
    }
}
