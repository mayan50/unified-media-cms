package com.unifiedmedia.cms.pipeline.nodes.scraper.qqreading;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class QqReadingSearchProvider extends NovelSearchProvider {
    public QqReadingSearchProvider() { this(PublicNovelClient::fetch); }
    QqReadingSearchProvider(PublicNovelClient.Fetcher fetcher) {
        super("qqreading", "QqReadingMetadataSource", "QQ阅读", "吞噬星空2起源大陆",
                (cache, cancel) -> new QqReadingClient(cache, cancel, fetcher));
    }
}
