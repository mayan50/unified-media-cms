package com.unifiedmedia.cms.pipeline.nodes.scraper.qimao;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class QimaoMetadataPlugin extends NovelMetadataSource {
    public QimaoMetadataPlugin() { this(PublicNovelClient::fetch); }
    QimaoMetadataPlugin(PublicNovelClient.Fetcher fetcher) {
        super("qimao", "QimaoMetadataSource", "七猫中文网",
                (cache, cancel) -> new QimaoClient(cache, cancel, fetcher));
    }
}
