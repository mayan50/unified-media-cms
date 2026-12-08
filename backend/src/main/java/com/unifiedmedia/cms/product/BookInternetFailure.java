package com.unifiedmedia.cms.product;

/** A failed or uncertain paid call, not a persistence or ownership failure. */
public final class BookInternetFailure extends IllegalStateException {
    private final com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code code;
    public BookInternetFailure(String message) { this(message,null); }
    public BookInternetFailure(String message,com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code code) {
        super(message);this.code=code;
    }
    public com.unifiedmedia.cms.pipeline.spi.AiCapabilityException.Code code(){return code;}
}
