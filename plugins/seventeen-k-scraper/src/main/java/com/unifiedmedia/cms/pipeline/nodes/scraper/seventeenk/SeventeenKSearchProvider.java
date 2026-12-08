package com.unifiedmedia.cms.pipeline.nodes.scraper.seventeenk;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class SeventeenKSearchProvider extends NovelSearchProvider {
    public SeventeenKSearchProvider() { this(PublicNovelClient::fetch); }
    SeventeenKSearchProvider(PublicNovelClient.Fetcher fetcher) {
        super("seventeen-k", "SeventeenKMetadataSource", "17K小说网", "龙纹战神",
                (cache, cancel) -> new SeventeenKClient(cache, cancel, fetcher));
    }
}
