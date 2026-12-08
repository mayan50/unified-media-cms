package com.unifiedmedia.cms.pipeline.nodes.scraper.changpei;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class ChangpeiMetadataPlugin extends NovelMetadataSource {
    public ChangpeiMetadataPlugin() { this(PublicNovelClient::fetch); }
    ChangpeiMetadataPlugin(PublicNovelClient.Fetcher fetcher) {
        super("changpei", "ChangpeiMetadataSource", "长佩文学",
                (cache, cancel) -> new ChangpeiClient(cache, cancel, fetcher));
    }
}
