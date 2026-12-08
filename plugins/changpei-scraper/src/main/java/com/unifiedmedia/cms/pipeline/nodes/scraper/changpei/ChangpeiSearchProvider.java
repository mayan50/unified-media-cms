package com.unifiedmedia.cms.pipeline.nodes.scraper.changpei;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension
public final class ChangpeiSearchProvider extends NovelSearchProvider {
    public ChangpeiSearchProvider() { this(PublicNovelClient::fetch); }
    ChangpeiSearchProvider(PublicNovelClient.Fetcher fetcher) {
        super("changpei", "ChangpeiMetadataSource", "长佩文学", "十世禅",
                (cache, cancel) -> new ChangpeiClient(cache, cancel, fetcher));
    }
}
