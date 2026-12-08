package com.unifiedmedia.cms.pipeline.spi;

/** 集成层在插件注册时注入同一缓存服务；无静态 Service Locator。 */
public interface MetadataCacheAware {
    void setMetadataLookupCache(MetadataLookupCache cache);
}
