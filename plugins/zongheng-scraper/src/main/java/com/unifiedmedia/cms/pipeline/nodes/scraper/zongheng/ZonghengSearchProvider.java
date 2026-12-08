package com.unifiedmedia.cms.pipeline.nodes.scraper.zongheng;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class ZonghengSearchProvider extends NovelSearchProvider {
    public ZonghengSearchProvider() { this(PublicNovelClient::fetch); }
    ZonghengSearchProvider(PublicNovelClient.Fetcher fetcher) {
        super("zongheng", "ZonghengMetadataSource", "纵横中文网", "剑来",
                (cache, cancel) -> new ZonghengClient(cache, cancel, fetcher));
    }
}
