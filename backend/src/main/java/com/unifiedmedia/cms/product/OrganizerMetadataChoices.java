package com.unifiedmedia.cms.product;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.AiCapability;
import com.unifiedmedia.cms.plugin.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.util.*;

/** Explicit search, then server-issued selection. Merely searching never adopts metadata. */
@Service @RequiredArgsConstructor
public class OrganizerMetadataChoices {
    private final FileMetadataLookup regular;
    private final InternetMetadataExtractionService internet;
    private final JdbcTemplate jdbc;
    private final ObjectMapper mapper;
    public record Query(UUID storageNodeId,String path,String mediaType,String title,String author,String source,Integer year,
                        boolean confirmUsage,InternetMetadataExtractionService.Plan internetPlan) {}
    public record Choice(UUID id,ScraperSearchResult metadata) {}
    public record Results(List<Choice> candidates,List<String> warnings) {}
    public Results search(Query query) {
        if(query==null||query.storageNodeId()==null||query.path()==null||query.path().isBlank())throw new IllegalArgumentException("请选择一个文件");
        if(!"BOOK".equalsIgnoreCase(query.mediaType()))throw new IllegalArgumentException("当前整理仅支持图书");
        List<ScraperSearchResult> candidates;List<String> warnings;
        if("internet".equals(query.source())) {
            if(!query.confirmUsage())throw new IllegalArgumentException("互联网查询会使用搜索和模型额度，请先确认");
            var result=internet.extract(new InternetEvidenceExtractor.Identity(query.title(),query.author()),
                    query.internetPlan()==null?internet.savedPlan():internet.validatePlan(query.internetPlan()),
                    new AiCapability.Context(null,null,"organizer.metadata-search"),AiCapability.Cancellation.none());
            // Conflicting alternatives stay separate; don't hide different versions behind a merged card.
            var report=result.extraction();var entries=report.alternatives().isEmpty()?report.candidates():report.alternatives();
            candidates=entries.stream().map(OrganizerMetadataChoices::fromInternet).toList();
            warnings=report.conflictingFields().isEmpty()?List.of():List.of("资料存在不同说法，请核对后选择");
        }else{
            var result=regular.lookup(new FileMetadataLookup.Query(query.mediaType(),query.title(),query.author(),query.source(),query.year()));
            candidates=result.candidates();warnings=result.warnings();
        }
        jdbc.update("DELETE FROM organizer_metadata_choices WHERE expires_at < CURRENT_TIMESTAMP");
        var choices=new ArrayList<Choice>();
        for(var candidate:candidates) {
            var snapshot=SelectedMetadata.from(candidate);var id=UUID.randomUUID();
            try {
                jdbc.update("INSERT INTO organizer_metadata_choices(id,storage_node_id,source_path,media_type,metadata,expires_at) VALUES (?,?,?,?,?::jsonb,CURRENT_TIMESTAMP + INTERVAL '24 hours')",
                        id,query.storageNodeId(),query.path(),"BOOK",mapper.writeValueAsString(snapshot));
            }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("候选资料无法保存");}
            choices.add(new Choice(id,candidate));
        }
        return new Results(List.copyOf(choices),warnings);
    }
    public SelectedMetadata resolve(UUID id,UUID storageNode,String path) {
        var found=jdbc.query("SELECT metadata::text FROM organizer_metadata_choices WHERE id=? AND storage_node_id=? AND source_path=? AND media_type='BOOK' AND expires_at>CURRENT_TIMESTAMP",
                (rs,row)->rs.getString(1),id,storageNode,path);
        if(found.size()!=1)throw new IllegalArgumentException("所选资料已过期或不属于当前文件，请重新确认；系统不会自动再次查询");
        try{return mapper.readValue(found.get(0),SelectedMetadata.class);}
        catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("所选资料不可读取，请重新确认");}
    }
    private static ScraperSearchResult fromInternet(InternetEvidenceExtractor.Candidate candidate) {
        var asset=new AssetDraft();asset.setMediaType("BOOK");var detail=new BookDetailDraft();
        var fields=new LinkedHashMap<String,FieldValue>();
        candidate.fields().forEach((name,value)->fields.put(name,FieldValue.of(value.value(),Confidence.HIGH,value.evidence().get(0).url())));
        new com.unifiedmedia.cms.pipeline.sync.DefaultMetadataMergeStrategy().merge(asset,detail,new EnrichmentResult("internet",fields),Confidence.MEDIUM);
        String url=candidate.fields().get("title").evidence().get(0).url();
        return new ScraperSearchResult("internet",null,url,asset,detail,Map.of());
    }
}
