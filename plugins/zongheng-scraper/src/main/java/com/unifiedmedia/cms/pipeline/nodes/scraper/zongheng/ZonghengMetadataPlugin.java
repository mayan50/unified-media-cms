package com.unifiedmedia.cms.pipeline.nodes.scraper.zongheng;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class ZonghengMetadataPlugin extends NovelMetadataSource {
    public ZonghengMetadataPlugin() { this(PublicNovelClient::fetch); }
    ZonghengMetadataPlugin(PublicNovelClient.Fetcher fetcher) {
        super("zongheng", "ZonghengMetadataSource", "纵横中文网",
                (cache, cancel) -> new ZonghengClient(cache, cancel, fetcher));
    }
}
