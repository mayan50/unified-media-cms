package com.unifiedmedia.cms.pipeline.nodes.scraper.fanqie;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class FanqieMetadataPlugin extends NovelMetadataSource {
    public FanqieMetadataPlugin() { this(PublicNovelClient::fetch); }
    FanqieMetadataPlugin(PublicNovelClient.Fetcher fetcher) {
        super("fanqie", "FanqieMetadataSource", "番茄小说",
                (cache, cancel) -> new FanqieClient(cache, cancel, fetcher));
    }
}
