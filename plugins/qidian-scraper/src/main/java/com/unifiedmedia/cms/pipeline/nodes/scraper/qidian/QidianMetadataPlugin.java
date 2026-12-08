package com.unifiedmedia.cms.pipeline.nodes.scraper.qidian;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec;
import org.pf4j.Extension;
import java.util.*;

@Extension
public final class QidianMetadataPlugin implements BookMetadataPlugin {
    static final String CONFIGURATION_ID="QidianMetadataSource";
    private final QidianClient.Fetcher fetcher;
    public QidianMetadataPlugin(){this(QidianClient::fetch);}
    QidianMetadataPlugin(QidianClient.Fetcher fetcher){this.fetcher=fetcher;}
    @Override public String sourceId(){return "qidian";}
    @Override public Declaration declaration(){return new Declaration(CONFIGURATION_ID,"起点中文网",true,
            new PluginConfigurationSpec(List.of(ConfigFieldDef.secret("cookie","Cookie"),ConfigFieldDef.sourcePriority()),Set.of()),Set.of(),"webnovel",false);}
    @Override public Result lookup(Input input) {
        input.cancellationCheckpoint().run();
        try(var secret=input.credential().get()) {
            byte[] cookie=secret==null?null:secret.copyBytes();
            try {
                var client=new QidianClient(input.cache(),fetcher,cookie,input.cancellationCheckpoint());
                QidianClient.Book selected;
                if(input.externalId()!=null&&!input.externalId().isBlank())selected=client.detail(input.externalId());
                else {
                    var books=client.search(input.title());
                    if(books.isEmpty())return new Result(Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
                    var match=TitleMatchUtil.match(input.title(),input.author(),books.stream().map(QidianClient.Book::candidate).toList());
                    // Qidian also returns loosely related books; none matching the title is a miss, not a decision.
                    if(match.reason()==TitleMatchUtil.MatchReason.NO_TITLE_MATCH)
                        return new Result(Status.NOT_FOUND,Map.of(),null,false,List.of(),null);
                    if(match.candidate()==null)return new Result(Status.NEEDS_SELECTION,Map.of(),null,false,List.of(),
                            new SourceArbitrationRequest("qidian",input.title(),input.author(),books.size(),
                                    books.stream().limit(5).map(QidianClient.Book::title).toList(),match.reason(),
                                    books.stream().limit(10).map(b->new SourceArbitrationRequest.CandidateSummary(
                                            "qidian",b.id(),b.title(),List.of(b.author()),b.summary(),null,
                                            null,null,null,null,null,b.status(),b.categories(),List.of())).toList()));
                    selected=client.detail(match.candidate().externalId());
                }
                boolean complete=selected.summary()!=null&&!selected.summary().isBlank();
                return new Result(Status.FOUND,QidianClient.fields(selected),selected.cover(),complete,List.of(),null);
            }finally{if(cookie!=null)Arrays.fill(cookie,(byte)0);}
        }
    }
}
