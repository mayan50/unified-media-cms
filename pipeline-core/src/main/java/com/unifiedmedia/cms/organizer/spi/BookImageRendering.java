package com.unifiedmedia.cms.organizer.spi;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Pixel-only contract. The host owns background resources, adoption and publication. */
public interface BookImageRendering {
    int MAX_IMAGE_BYTES = 12 * 1024 * 1024;
    record Request(String title, String author, UUID seed, Map<String, Object> parameters, byte[] background) {
        public Request {
            Objects.requireNonNull(seed);
            parameters = Map.copyOf(parameters);
            background = background == null ? null : background.clone();
        }
        @Override public byte[] background() { return background == null ? null : background.clone(); }
        @Override public String toString() { return "ImageRequest{text=***, background=***}"; }
    }
    record Image(byte[] png, int width, int height) {
        public Image {
            if (png == null || png.length == 0 || png.length > MAX_IMAGE_BYTES || width < 1 || height < 1
                    || (long) width * height > 24_000_000)
                throw new IllegalArgumentException("插件图片为空或超出限制");
            png = png.clone();
        }
        @Override public byte[] png() { return png.clone(); }
        @Override public String toString() { return "GeneratedImage{image=***}"; }
    }
    default String configurationEditor() { return ""; }
    default Map<String, Object> effectiveParameters(UUID seed, Map<String, Object> parameters) {
        return Map.copyOf(parameters);
    }
    Image render(Request request);
}
