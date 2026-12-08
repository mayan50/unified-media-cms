package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.spi.BasicMetadataExtractor;

/** EPUB: reuse the reader's embedded fields; rules fill absent fields. No second ZIP parse. */
public final class EpubBasicMetadataExtractor implements BasicMetadataExtractor {
    private final MediaFormat format;
    public EpubBasicMetadataExtractor(){this(MediaFormat.EPUB);}
    public EpubBasicMetadataExtractor(MediaFormat format){this.format=format;}
    @Override public MediaFormat format() { return format; }
    @Override public Result extract(Input input) {
        if (input.format()!=format()) throw new IllegalArgumentException("EPUB提取器输入格式不匹配");
        return new BookIdentityRules().extract(input);
    }
}
