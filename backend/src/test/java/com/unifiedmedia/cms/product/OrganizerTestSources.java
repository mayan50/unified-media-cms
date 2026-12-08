package com.unifiedmedia.cms.product;
import java.util.List;
import static org.mockito.Mockito.*;

final class OrganizerTestSources {
    static OrganizerSourceRegistry registry() {
        var registry=mock(OrganizerSourceRegistry.class);
        when(registry.current()).thenReturn(List.of(
                new OrganizerSourceRegistry.Source("jjwxc","晋江文学城","jjwxc-scraper","JjwxcScraperNode",true,true),
                new OrganizerSourceRegistry.Source("douban","豆瓣图书","douban-scraper","DoubanScraperNode",true,true)));
        when(registry.inputFormats()).thenReturn(java.util.Set.of(com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT));
        return registry;
    }
    static BuiltInProductCatalog catalog() { return new BuiltInProductCatalog(registry()); }
}
