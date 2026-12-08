package com.unifiedmedia.cms.content;

import javax.imageio.ImageIO;
import javax.imageio.stream.ImageInputStream;
import java.io.IOException;
import java.nio.file.Path;

/** Reads image headers, not a full raster. Unknown codecs remain unknown, never invented dimensions. */
public record CoverImageDimensions(int width, int height) {
    public CoverImageDimensions {
        if (width <= 0 || height <= 0) throw new IllegalArgumentException("图片尺寸无效");
    }

    public long pixels() { return (long) width * height; }

    public double aspectRatio() { return (double) width / height; }

    public static java.util.Optional<CoverImageDimensions> inspect(Path file) {
        try (ImageInputStream input = ImageIO.createImageInputStream(file.toFile())) {
            if (input == null) throw new IllegalArgumentException("来源图片无法读取");
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) return java.util.Optional.empty();
            var reader = readers.next();
            try {
                reader.setInput(input, true, true);
                return java.util.Optional.of(new CoverImageDimensions(reader.getWidth(0), reader.getHeight(0)));
            } finally {
                reader.dispose();
            }
        } catch (IOException | IndexOutOfBoundsException invalid) {
            // Do not attach decoder exceptions: some include local paths or input details.
            throw new IllegalArgumentException("来源图片尺寸无法读取");
        }
    }
}
