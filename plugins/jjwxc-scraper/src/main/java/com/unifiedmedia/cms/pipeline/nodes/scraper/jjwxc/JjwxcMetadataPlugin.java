package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client.*;
import org.pf4j.Extension;
import java.util.*;

/** Fixed-stage extension; no node execution context or port transport. */
@Extension
public final class JjwxcMetadataPlugin implements BookMetadataPlugin,com.unifiedmedia.cms.organizer.spi.AuthorProfileProvider {
    @Override public String profileVersion() { return JjwxcAuthorClient.PROFILE_VERSION; }
    @Override public Map<String,String> lookupAuthor(String name,String sourceId,com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache cache,Runnable cancellation) {
        cancellation.run();
        try(var http=new JjwxcHttpClient(){
            @Override protected int timeoutMillis(){return 10000;}
            @Override protected long maxResponseBytes(){return 1024*1024;}
        }) {
            var profile=new JjwxcAuthorClient(cache,http::fetchHtml).lookup(name,sourceId);
            cancellation.run();return profile;
        }
    }
    @Override public String sourceId() { return "jjwxc"; }
    @Override public Declaration declaration() {
        return new Declaration("JjwxcScraperNode","晋江文学城",true,new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(
                List.of(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.secret("cookie","Cookie"),
                        com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.text("novelId","作品ID","可选：直接指定晋江作品ID（novelid），跳过搜索直接获取详情"),
                        com.unifiedmedia.cms.pipeline.core.ConfigFieldDef.sourcePriority()),Set.of()),Set.of("novelId"),"webnovel",true);
    }

    @Override public Result lookup(Input input) throws Exception {
        input.cancellationCheckpoint().run();
        try (var secret = input.credential().get()) {
            byte[] cookie = secret == null ? null : secret.copyBytes();
            try (var http = new JjwxcHttpClient(cookie)) {
                var search = new JjwxcSearchClient(http, input.cache());
                var details = new JjwxcDetailClient(http, input.cache());
                var lookup = new JjwxcBookLookup((title, author) -> {
                    input.cancellationCheckpoint().run();
                    return search.search(title, author);
                }, candidate -> {
                    input.cancellationCheckpoint().run();
                    return details.fetchDetail(candidate);
                });
                var result = lookup.lookup(input.title(), input.author(), input.externalId());
                return switch (result.status()) {
                    case NOT_FOUND -> new Result(Status.NOT_FOUND, Map.of(), null, false, List.of(), null);
                    case NEEDS_SELECTION -> new Result(Status.NEEDS_SELECTION, Map.of(), null, false, List.of(), result.selection());
                    case FOUND -> {
                        var fields=new LinkedHashMap<>(JjwxcMetadataMapper.fields(result.detail()));
                        var candidate=result.detail().getCandidate();
                        String author=JjwxcAuthorClient.singleAuthor(candidate.authors());
                        input.cancellationCheckpoint().run();
                        var profile=JjwxcAuthorClient.reference(author,result.detail().getDetail().getExtra().get("authorId"));
                        if(!profile.isEmpty())fields.put("authorProfiles",com.unifiedmedia.cms.pipeline.core.FieldValue.of(List.of(profile),com.unifiedmedia.cms.pipeline.core.Confidence.HIGH));
                        input.cancellationCheckpoint().run();
                        yield new Result(Status.FOUND, fields,candidate.coverUrl(), result.detail().isComplete(),result.detail().getWarnings(),null);
                    }
                };
            } finally {
                if (cookie != null) Arrays.fill(cookie, (byte) 0);
            }
        }
    }
}
