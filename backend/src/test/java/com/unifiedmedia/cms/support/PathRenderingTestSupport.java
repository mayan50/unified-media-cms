package com.unifiedmedia.cms.support;

public final class PathRenderingTestSupport {
    private PathRenderingTestSupport() {}
    public static com.unifiedmedia.cms.service.OutputPathRenderer renderer() {
        return new com.unifiedmedia.cms.service.OutputPathRenderer(new com.unifiedmedia.cms.config.PebbleConfig().pebbleEngine());
    }
}
