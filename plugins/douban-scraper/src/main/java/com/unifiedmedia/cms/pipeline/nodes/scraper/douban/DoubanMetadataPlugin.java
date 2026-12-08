package com.unifiedmedia.cms.pipeline.nodes.scraper.douban;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import com.unifiedmedia.cms.pipeline.spi.PluginCallConfiguration;
import org.pf4j.Extension;
import java.util.*;

@Extension
public final class DoubanMetadataPlugin implements BookMetadataPlugin {
    private final DoubanSearchClient.Fetcher fetcher;
    private final DoubanRequestGate requests;
    public DoubanMetadataPlugin() { this(DoubanSearchClient::fetch, DoubanRequestGate.SHARED); }
    DoubanMetadataPlugin(DoubanSearchClient.Fetcher fetcher) {
        this(fetcher, new DoubanRequestGate(java.time.Clock.systemUTC()));
    }
    DoubanMetadataPlugin(DoubanSearchClient.Fetcher fetcher, DoubanRequestGate requests) {
        this.fetcher = Objects.requireNonNull(fetcher);
        this.requests = requests;
    }
    @Override public String sourceId() { return "douban"; }
    @Override public Declaration declaration() {
        return new Declaration("DoubanScraperNode","豆瓣图书",true,new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(
                List.of(ConfigFieldDef.secret("cookie","Cookie"), ConfigFieldDef.sourcePriority(),
                        ConfigFieldDef.select(DoubanRequestGate.CONFIG_KEY,"访问受限后暂停（分钟）",
                                DoubanRequestGate.DEFAULT_MINUTES,List.of("30","60","120","240","360"))),Set.of()),Set.of(),"published",true);
    }

    @Override public Result lookup(Input input) {
        return lookup(input, DoubanRequestGate.DEFAULT_MINUTES);
    }

    @Override public Result lookupConfigured(Input input, PluginCallConfiguration configuration) {
        return lookup(input, DoubanRequestGate.minutes(configuration));
    }

    private Result lookup(Input input, String minutes) {
        input.cancellationCheckpoint().run();
        try (var secret = input.credential().get()) {
            byte[] cookie = secret == null ? null : secret.copyBytes();
            try {
                DoubanSearchClient.Fetcher guarded = (url, header) -> requests.call(minutes, () -> fetcher.fetch(url, header));
                var search = new DoubanSearchClient(input.cache(), guarded);
                var details = new DoubanDetailClient(input.cache(), guarded);
                var lookup = new DoubanBookLookup(query -> {
                    input.cancellationCheckpoint().run();
                    return search.search(query, cookie);
                }, candidate -> {
                    input.cancellationCheckpoint().run();
                    return details.enrich(candidate, cookie);
                });
                var result = lookup.lookup(input.title(), input.author(), input.isbn(), input.externalId());
                return switch (result.status()) {
                    case NOT_FOUND -> new Result(Status.NOT_FOUND, Map.of(), null, false, List.of(), null);
                    case NEEDS_SELECTION -> new Result(Status.NEEDS_SELECTION, Map.of(), null, false, List.of(), result.selection());
                    case FOUND -> new Result(Status.FOUND, DoubanMetadataMapper.fields(result.detail()),
                            result.detail().coverUrl(), true, List.of(), null);
                };
            } finally {
                if (cookie != null) Arrays.fill(cookie, (byte) 0);
            }
        }
    }
}
