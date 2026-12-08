package com.unifiedmedia.cms.pipeline.nodes.scraper.qqreading;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class QqReadingMetadataPlugin extends NovelMetadataSource {
    public QqReadingMetadataPlugin() { this(PublicNovelClient::fetch); }
    QqReadingMetadataPlugin(PublicNovelClient.Fetcher fetcher) {
        super("qqreading", "QqReadingMetadataSource", "QQ阅读",
                (cache, cancel) -> new QqReadingClient(cache, cancel, fetcher));
    }
}
