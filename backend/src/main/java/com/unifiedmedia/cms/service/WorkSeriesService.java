package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.*;

/** Series is navigation between distinct works, never a content/version merge. */
@Service @RequiredArgsConstructor @Transactional(readOnly=true)
public class WorkSeriesService {
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;
    public record Member(UUID assetId,String title,BigDecimal number,String evidence) {}
    public record Page(String name,String evidence,boolean authorQualified,List<Member> members,long total,int page,int size) {}
    private record Source(Member member,String series,List<String> authors) {}
    private static final String PROJECTION="""
        SELECT s.id,s.title,s.author_names,
          CASE WHEN jsonb_exists(g.adopted_metadata,'series') THEN g.adopted_metadata->>'series'
               WHEN jsonb_exists(g.adopted_metadata,'seriesName') THEN g.adopted_metadata->>'seriesName'
               ELSE s.series_name END AS effective_series,
          CASE WHEN g.id IS NOT NULL THEN
            CASE WHEN coalesce(g.adopted_metadata->>'seriesNumber','') ~ '^[0-9]{1,6}([.][0-9]{1,6})?$'
                 THEN (g.adopted_metadata->>'seriesNumber')::numeric END
            ELSE CASE WHEN m.asset_id IS NOT NULL THEN m.series_number ELSE d.series_number END END AS series_number,
          CASE WHEN g.id IS NOT NULL THEN 'GROUP_ADOPTED' WHEN m.asset_id IS NOT NULL THEN 'WORK_METADATA' ELSE 'BOOK_METADATA' END AS evidence
        FROM library_asset_summaries s
        LEFT JOIN book_work_metadata m ON m.asset_id=s.id
        LEFT JOIN book_details d ON d.asset_id=s.id
        LEFT JOIN LATERAL (
          SELECT cg.id,cg.adopted_metadata FROM collection_groups cg WHERE cg.asset_id=s.id
            AND (jsonb_exists(cg.adopted_metadata,'series') OR jsonb_exists(cg.adopted_metadata,'seriesName'))
            AND (CAST(:library AS uuid) IS NULL OR cg.library_id=CAST(:library AS uuid))
          ORDER BY cg.created_at,cg.id LIMIT 1
        ) g ON TRUE
        WHERE s.media_type='BOOK'
          AND (CAST(:library AS uuid) IS NULL OR EXISTS(SELECT 1 FROM collection_groups scope WHERE scope.asset_id=s.id AND scope.library_id=CAST(:library AS uuid)))
        """;

    public Page browse(UUID assetId,UUID library,int page,int size) {
        if(page<0||size<1||size>100)throw new IllegalArgumentException("系列分页范围无效");
        var params=new HashMap<String,Object>();params.put("library",library==null?null:library.toString());params.put("asset",assetId);
        var source=jdbc.query(PROJECTION+" AND s.id=:asset",params,this::source).stream().findFirst()
                .orElseThrow(()->new IllegalArgumentException("作品不存在或不在当前资源库"));
        String key=canonical(source.series());
        var authors=source.authors().stream().map(WorkSeriesService::canonical)
                .filter(a->!a.isEmpty()&&!Set.of("作者未知","未知","佚名","匿名","unknown author","unknown","anonymous").contains(a)).distinct().toList();
        if(key.isEmpty())return new Page("",source.member().evidence(),!authors.isEmpty(),List.of(),0,page,size);
        if(authors.isEmpty())return new Page(source.series(),source.member().evidence(),false,
                page==0?List.of(source.member()):List.of(),1,page,size);
        params.put("series",key);params.put("authors",authors);params.put("limit",size);params.put("offset",Math.multiplyExact((long)page,size));
        String candidates="WITH candidates AS ("+PROJECTION+") ";
        String condition="lower(btrim(normalize(coalesce(effective_series,''),NFKC)))=:series AND EXISTS (SELECT 1 FROM jsonb_array_elements_text(author_names) a(value) WHERE lower(btrim(normalize(value,NFKC))) IN (:authors))";
        Long total=jdbc.queryForObject(candidates+"SELECT count(*) FROM candidates WHERE "+condition,params,Long.class);
        var members=jdbc.query(candidates+"SELECT * FROM candidates WHERE "+condition+" ORDER BY series_number NULLS LAST,lower(title),id LIMIT :limit OFFSET :offset",params,(r,n)->member(r));
        return new Page(source.series(),source.member().evidence(),true,members,total==null?0:total,page,size);
    }
    private Source source(ResultSet row,int index)throws SQLException {
        try {return new Source(member(row),row.getString("effective_series"),json.readValue(row.getString("author_names"),new TypeReference<List<String>>(){}));}
        catch(java.io.IOException error){throw new IllegalStateException("系列作者资料无法读取",error);}
    }
    private static Member member(ResultSet row)throws SQLException {
        return new Member(row.getObject("id",UUID.class),row.getString("title"),row.getBigDecimal("series_number"),row.getString("evidence"));
    }
    static String canonical(String value) {return Normalizer.normalize(Objects.toString(value,""),Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);}
}
