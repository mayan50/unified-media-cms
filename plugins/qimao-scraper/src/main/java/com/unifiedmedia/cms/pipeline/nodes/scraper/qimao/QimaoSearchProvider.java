package com.unifiedmedia.cms.pipeline.nodes.scraper.qimao;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class QimaoSearchProvider extends NovelSearchProvider {
    public QimaoSearchProvider() { this(PublicNovelClient::fetch); }
    QimaoSearchProvider(PublicNovelClient.Fetcher fetcher) {
        super("qimao", "QimaoMetadataSource", "七猫中文网", "盖世神医",
                (cache, cancel) -> new QimaoClient(cache, cancel, fetcher));
    }
}
