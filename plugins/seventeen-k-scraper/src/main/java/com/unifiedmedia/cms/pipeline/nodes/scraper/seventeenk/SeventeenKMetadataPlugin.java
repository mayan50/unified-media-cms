package com.unifiedmedia.cms.pipeline.nodes.scraper.seventeenk;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class SeventeenKMetadataPlugin extends NovelMetadataSource {
    public SeventeenKMetadataPlugin() { this(PublicNovelClient::fetch); }
    SeventeenKMetadataPlugin(PublicNovelClient.Fetcher fetcher) {
        super("seventeen-k", "SeventeenKMetadataSource", "17K小说网",
                (cache, cancel) -> new SeventeenKClient(cache, cancel, fetcher));
    }
}
