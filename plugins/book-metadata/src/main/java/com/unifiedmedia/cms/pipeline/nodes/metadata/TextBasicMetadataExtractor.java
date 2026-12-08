package com.unifiedmedia.cms.pipeline.nodes.metadata;

import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.spi.BasicMetadataExtractor;

/** TXT: explicit filename and bounded front-matter rules, with no inference or network. */
public final class TextBasicMetadataExtractor implements BasicMetadataExtractor {
    @Override public MediaFormat format() { return MediaFormat.TXT; }
    @Override public Result extract(Input input) {
        if (input.format()!=format()) throw new IllegalArgumentException("TXT提取器输入格式不匹配");
        return new BookIdentityRules().extract(input);
    }
}
