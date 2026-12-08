package com.unifiedmedia.cms.content.cover;

/** Only rendering/invalid plugin output; configuration, resources and persistence stay fatal. */
public final class BookImageGenerationFailure extends IllegalStateException {
    public BookImageGenerationFailure() { super("封面插件未能生成有效图片，已有资料保留"); }
}
