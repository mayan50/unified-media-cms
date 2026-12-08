package com.unifiedmedia.cms.pipeline.nodes.scraper.fanqie;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class FanqieSearchProvider extends NovelSearchProvider {
    public FanqieSearchProvider() { this(PublicNovelClient::fetch); }
    FanqieSearchProvider(PublicNovelClient.Fetcher fetcher) {
        super("fanqie", "FanqieMetadataSource", "番茄小说", "我在精神病院学斩神",
                (cache, cancel) -> new FanqieClient(cache, cancel, fetcher));
    }
}
