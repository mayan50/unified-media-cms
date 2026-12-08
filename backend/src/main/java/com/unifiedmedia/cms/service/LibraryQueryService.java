package com.unifiedmedia.cms.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.dto.AssetSummaryDTO;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.text.Normalizer;
import java.util.*;

/** Library read model: bounded result pages without hydrating bodies, chapter catalogs or JPA collections. */
@Service @RequiredArgsConstructor @Transactional(readOnly=true)
public class LibraryQueryService {
    private final NamedParameterJdbcTemplate jdbc;
    private final ObjectMapper json;
    private static final String FILE_IN_LIBRARY = """
            EXISTS (SELECT 1 FROM collection_files cf JOIN collection_groups cg ON cg.id=cf.group_id
                    WHERE cf.asset_file_id=f.id AND cg.asset_id=s.id AND cg.library_id=:library)
            """;
    private static final String MISSING_SUMMARY = """
            NOT COALESCE(
              (SELECT CASE jsonb_typeof(adopted.value)
                        WHEN 'string' THEN btrim(adopted.value #>> '{}') <> ''
                        WHEN 'array' THEN EXISTS (SELECT 1 FROM jsonb_array_elements(adopted.value) e(value)
                                                  WHERE jsonb_typeof(e.value)='string' AND btrim(e.value #>> '{}')<>'')
                        ELSE FALSE END
               FROM (SELECT DISTINCT ON (field.key) field.key, cg.adopted_metadata->field.key AS value
                     FROM collection_groups cg CROSS JOIN (VALUES ('summary'),('tagline')) field(key)
                     WHERE cg.asset_id=s.id AND jsonb_exists(cg.adopted_metadata, field.key)
                     ORDER BY field.key,cg.created_at ASC NULLS LAST,cg.id) adopted
               WHERE jsonb_typeof(adopted.value) IN ('null','string','array')
               ORDER BY adopted.key LIMIT 1),
              (SELECT btrim(COALESCE(CASE WHEN m.asset_id IS NOT NULL THEN m.summary ELSE a.summary END,''))<>''
               FROM assets a LEFT JOIN book_work_metadata m ON m.asset_id=a.id WHERE a.id=s.id), FALSE)
            """;
    private volatile Boolean chineseCollation;
    private String titleOrder(){if(chineseCollation==null)chineseCollation=Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM pg_collation WHERE collname='zh-x-icu')",Map.of(),Boolean.class));return "library_search_key(title)"+(chineseCollation?" COLLATE \"zh-x-icu\"":"");}
    public record Query(String q,List<String> categories,List<String> tags,String author,String type,
                        String completion,String reading,String sort,String direction,int page,int size,List<UUID> ids,UUID library) {
        /** 既有调用方（作者页/集成测试）保持原 arity：不限定资源库范围。 */
        public Query(String q,List<String> categories,List<String> tags,String author,String type,
                     String completion,String reading,String sort,String direction,int page,int size,List<UUID> ids){
            this(q,categories,tags,author,type,completion,reading,sort,direction,page,size,ids,null);
        }
    }
    public record Page(List<AssetSummaryDTO> items,long total,int page,int size) {}
    public record Facets(List<String> categories,List<String> tags,List<String> completionStatuses,List<String> mediaTypes,
                        List<String> formats) {}
    private record Sql(String where,String score,Map<String,Object> values) {}
    public Page search(Query request) {
        return search(request, null, List.of());
    }
    public Page search(Query request, String format, List<String> missing) {
        if(request.page()<0||request.size()<1||request.size()>100)throw new IllegalArgumentException("分页范围无效");
        var sql=conditions(request,format,missing);var values=new HashMap<>(sql.values());
        Long total=jdbc.queryForObject("SELECT count(*) FROM library_asset_summaries s WHERE "+sql.where(),values,Long.class);
        values.put("limit",request.size());values.put("offset",Math.multiplyExact((long)request.page(),request.size()));
        String direction="desc".equals(request.direction())||(request.direction()==null&&"recent".equals(request.sort()))?" DESC":" ASC";
        String order=switch(Objects.toString(request.sort(),"")) {
            case "title" -> titleOrder()+direction+",id";
            case "author" -> "library_search_key(author_names->>0)"+direction+","+titleOrder()+",id";
            case "words" -> "word_count"+direction+" NULLS LAST,id";
            case "recent" -> "created_at"+direction+" NULLS LAST,id";
            default -> ("0".equals(sql.score())?"":"("+sql.score()+") DESC,")+titleOrder()+",id";
        };
        var items=jdbc.query("SELECT s.* FROM library_asset_summaries s WHERE "+sql.where()+" ORDER BY "+order+" LIMIT :limit OFFSET :offset",values,this::summary);
        hydrateReadableFiles(items, request.library());
        return new Page(items,total==null?0:total,request.page(),request.size());
    }
    private void hydrateReadableFiles(List<AssetSummaryDTO> items, UUID library) {
        if (items == null || items.isEmpty()) return;
        var assetIds = items.stream().map(AssetSummaryDTO::getId).filter(Objects::nonNull).distinct().toList();
        if (assetIds.isEmpty()) return;
        var params = new HashMap<String, Object>();
        params.put("assetIds", assetIds);
        String libraryFilter = "";
        if (library != null) {
            params.put("library", library);
            libraryFilter = """
                     AND EXISTS (SELECT 1 FROM collection_files cf JOIN collection_groups cg ON cg.id=cf.group_id
                                 WHERE cf.asset_file_id=f.id AND cg.asset_id=f.asset_id AND cg.library_id=:library)
                    """;
        }
        var byAsset = new HashMap<UUID, AssetSummaryDTO.ReadableFile>();
        jdbc.query("""
                SELECT DISTINCT ON (f.asset_id) f.asset_id, f.id AS file_id, upper(f.media_format) AS format
                FROM asset_files f
                LEFT JOIN reading_progress rp ON rp.asset_id = f.asset_id AND rp.file_id = f.id
                WHERE f.asset_id IN (:assetIds)
                  AND f.publication_state = 'VALID'
                  AND f.storage_node_id IS NOT NULL
                  AND f.remote_path IS NOT NULL AND btrim(f.remote_path) <> ''
                  AND upper(f.media_format) IN ('EPUB', 'PDF', 'TXT', 'CBZ')
                """ + libraryFilter + """
                ORDER BY f.asset_id,
                         (rp.updated_at IS NOT NULL) DESC,
                         rp.updated_at DESC NULLS LAST,
                         CASE
                           WHEN f.publication_purpose = 'ORIGINAL_SOURCE'
                                OR f.media_details->>'assetRole' = 'ORIGINAL_SOURCE' THEN 0
                           WHEN f.publication_purpose = 'BOOK_DOCUMENT' THEN 1
                           ELSE 2
                         END,
                         f.created_at ASC, f.id ASC
                """, params, rs -> {
            byAsset.put(rs.getObject("asset_id", UUID.class),
                    new AssetSummaryDTO.ReadableFile(rs.getObject("file_id", UUID.class), rs.getString("format")));
        });
        for (var item : items) {
            item.setReadableFile(byAsset.get(item.getId()));
        }
    }
    public Optional<AssetSummaryDTO> find(UUID id){return jdbc.query("SELECT * FROM library_asset_summaries WHERE id=:id",Map.of("id",id),this::summary).stream().findFirst();}
    /** Rank association signals in SQL so a detail page never materializes the full library. */
    public List<AssetSummaryDTO> related(AssetSummaryDTO source,int limit){
        if(limit<=0||source.getMediaType()==null)return List.of();
        var values=new HashMap<String,Object>();values.put("id",source.getId());values.put("type",source.getMediaType());values.put("limit",Math.min(limit,20));
        var authors=associationTerms(source.getAuthorNames()).stream().filter(x->!Set.of("佚名","未知","匿名","unknown","anonymous").contains(x)).toList();
        var categories=associationTerms(source.getCategoryNames());var tags=associationTerms(source.getTagNames());
        String series=associationKey(source.getSeriesName()),seriesMatch="FALSE";
        if(!series.isBlank()){values.put("series",series);seriesMatch=associationSql("series_name")+"=:series";}
        String authorMatch="FALSE";if(!authors.isEmpty()){values.put("authors",authors);authorMatch="EXISTS(SELECT 1 FROM jsonb_array_elements_text(author_names) t(value) WHERE "+associationSql("value")+" IN (:authors))";}
        String categoryCount="0",tagCount="0";
        if(!categories.isEmpty()){values.put("categories",categories);categoryCount="(SELECT count(DISTINCT "+associationSql("value")+") FROM jsonb_array_elements_text(category_names) t(value) WHERE "+associationSql("value")+" IN (:categories))";}
        if(!tags.isEmpty()){values.put("tags",tags);tagCount="(SELECT count(DISTINCT "+associationSql("value")+") FROM jsonb_array_elements_text(tag_names) t(value) WHERE "+associationSql("value")+" IN (:tags))";}
        if(series.isBlank()&&authors.isEmpty()&&categories.isEmpty()&&tags.isEmpty())return List.of();
        String scored="SELECT s.*,("+seriesMatch+") AS same_series,("+authorMatch+") AS same_author,("+categoryCount+"*2+"+tagCount+") AS overlap FROM library_asset_summaries s WHERE media_type=:type AND id<>:id";
        return jdbc.query("SELECT r.* FROM ("+scored+") r WHERE same_series OR same_author OR overlap>0 ORDER BY same_series DESC,same_author DESC,overlap DESC,"+associationSql("title")+",id LIMIT :limit",values,this::summary);
    }
    private static String associationSql(String column){return "lower(btrim(normalize(coalesce("+column+",''),NFKC)))";}
    private static String associationKey(String text){return Normalizer.normalize(Objects.toString(text,""),Normalizer.Form.NFKC).strip().toLowerCase(Locale.ROOT);}
    private static List<String> associationTerms(List<String> values){return values==null?List.of():values.stream().map(LibraryQueryService::associationKey).filter(x->!x.isBlank()).distinct().toList();}
    public List<AssetSummaryDTO> all() {return jdbc.query("SELECT * FROM library_asset_summaries ORDER BY id",Map.of(),this::summary);}
    public Facets facets(String type,UUID library) {
        var values=new HashMap<String,Object>();values.put("type",Objects.toString(type,""));
        String scope="(:type='' OR s.media_type=:type)";
        if(library!=null){values.put("library",library);scope+=" AND EXISTS(SELECT 1 FROM collection_groups cg WHERE cg.asset_id=s.id AND cg.library_id=:library)";}
        return new Facets(terms("category_names",scope,values),terms("tag_names",scope,values),
                jdbc.queryForList("SELECT DISTINCT completion_status FROM library_asset_summaries s WHERE "+scope+" AND completion_status IS NOT NULL AND completion_status<>'' ORDER BY completion_status",values,String.class),
                jdbc.queryForList("SELECT DISTINCT media_type FROM library_asset_summaries ORDER BY media_type",Map.of(),String.class),
                jdbc.queryForList("SELECT DISTINCT upper(f.media_format) AS format FROM library_asset_summaries s JOIN asset_files f ON f.asset_id=s.id WHERE "
                        +scope+" AND f.publication_state='VALID' AND upper(f.media_format) NOT IN ('', 'UNKNOWN')"
                        +(library==null?"":" AND "+FILE_IN_LIBRARY)+" ORDER BY format",values,String.class));
    }
    private List<String> terms(String column,String scope,Map<String,Object> values) {
        return jdbc.queryForList("SELECT min(value) AS name FROM library_asset_summaries s CROSS JOIN LATERAL jsonb_array_elements_text("+column+") t(value) WHERE "+scope+" AND library_search_key(value)<>'' GROUP BY library_search_key(value) ORDER BY count(*) DESC,min(value)",values,String.class);
    }
    private Sql conditions(Query q, String format, List<String> missing) {
        var clauses=new ArrayList<String>();clauses.add("TRUE");var values=new HashMap<String,Object>();
        var categories=terms(q.categories()).stream().flatMap(term->com.unifiedmedia.cms.pipeline.core.BookTaxonomy.equivalents(term,false).stream()).map(LibraryQueryService::key).distinct().toList();var tags=terms(q.tags());
        if(!categories.isEmpty()){values.put("categories",categories);clauses.add("EXISTS(SELECT 1 FROM jsonb_array_elements_text(category_names) t(value) WHERE library_search_key(value) IN (:categories))");}
        for(int i=0;i<tags.size();i++){values.put("tag"+i,com.unifiedmedia.cms.pipeline.core.BookTaxonomy.equivalents(tags.get(i),false).stream().map(LibraryQueryService::key).distinct().toList());clauses.add("EXISTS(SELECT 1 FROM jsonb_array_elements_text(tag_names) t(value) WHERE library_search_key(value) IN (:tag"+i+"))");}
        if(q.author()!=null&&!q.author().isBlank()){values.put("author",key(q.author()));clauses.add("EXISTS(SELECT 1 FROM jsonb_array_elements_text(author_names) t(value) WHERE library_search_key(value)=:author)");}
        if(q.type()!=null&&!q.type().isBlank()){values.put("type",q.type());clauses.add("media_type=:type");}
        if(q.completion()!=null&&!q.completion().isBlank()){values.put("completion",q.completion());clauses.add("completion_status=:completion");}
        if(q.reading()!=null&&!q.reading().isBlank()){values.put("reading",q.reading());clauses.add("coalesce(reading_status,'none')=:reading");}
        // 资源库范围：仅限已登记到该库版本组的作品；未归属任何库的旧流程内容只在“全部库”可见。
        // 过滤发生在 SQL 一致分页内，不存在先取一页再前端过滤的假范围结果。
        if(q.library()!=null){values.put("library",q.library());clauses.add("EXISTS(SELECT 1 FROM collection_groups cg WHERE cg.asset_id=s.id AND cg.library_id=:library)");}
        if(format!=null&&!format.isBlank()) {
            values.put("format",format.strip().toUpperCase(Locale.ROOT));
            clauses.add("EXISTS(SELECT 1 FROM asset_files f WHERE f.asset_id=s.id AND f.publication_state='VALID' AND upper(f.media_format)=:format"
                    +(q.library()==null?"":" AND "+FILE_IN_LIBRARY)+")");
        }
        if (missing != null) for (String field : new LinkedHashSet<>(missing)) {
            clauses.add(switch (field) {
                case "author" -> "NOT EXISTS (SELECT 1 FROM jsonb_array_elements_text(s.author_names) t(value) WHERE btrim(value)<>'')";
                case "cover" -> "btrim(coalesce(s.cover_proxy_url,''))='' AND btrim(coalesce(s.cover_url,''))=''";
                case "summary" -> MISSING_SUMMARY;
                default -> throw new IllegalArgumentException("未知的资料筛选项");
            });
        }
        if(q.ids()!=null){if(q.ids().size()>100)throw new IllegalArgumentException("作品数量过多");if(q.ids().isEmpty())clauses.add("FALSE");else{values.put("ids",q.ids());clauses.add("id IN (:ids)");}}
        String query=key(q.q());if(query.length()>8192)throw new IllegalArgumentException("搜索内容过长");
        var scores=new ArrayList<String>();
        if(!query.isEmpty()){
            values.put("query",query);
            scores.add("CASE WHEN library_search_key(title)=:query THEN 10000 WHEN starts_with(library_search_key(title),:query) THEN 8000 WHEN strpos(library_search_key(title),:query)>0 THEN 6000 ELSE 0 END");
            var tokens=com.unifiedmedia.cms.pipeline.core.BookTaxonomy.equivalents(query,false).size()>1 ? new String[]{query} : query.split(" ");if(tokens.length>32)throw new IllegalArgumentException("搜索词过多");
            for(int i=0;i<tokens.length;i++){
                String p=":term"+i;values.put("term"+i,tokens[i]);
                String authorExact=contains("author_names",p,true),authorContains=contains("author_names",p,false);
                String categoryExact=contains("category_names",p,true),categoryContains=contains("category_names",p,false);
                String tagExact=contains("tag_names",p,true),tagContains=contains("tag_names",p,false);
                var equivalent=com.unifiedmedia.cms.pipeline.core.BookTaxonomy.equivalents(tokens[i],false).stream().map(LibraryQueryService::key).distinct().toList();
                if (equivalent.size()>1) {
                    values.put("taxonomy"+i,equivalent);
                    categoryExact="EXISTS(SELECT 1 FROM jsonb_array_elements_text(category_names) t(value) WHERE library_search_key(value) IN (:taxonomy"+i+"))";
                    tagExact="EXISTS(SELECT 1 FROM jsonb_array_elements_text(tag_names) t(value) WHERE library_search_key(value) IN (:taxonomy"+i+"))";
                }
                String aliasMatch="EXISTS (SELECT 1 FROM book_work_metadata am CROSS JOIN LATERAL jsonb_array_elements_text(am.aliases) av(value) WHERE am.asset_id=s.id AND strpos(library_search_key(av.value),"+p+")>0)";
                String score="CASE WHEN library_search_key(title)="+p+" THEN 1000 WHEN strpos(library_search_key(title),"+p+")>0 THEN 700 WHEN "+aliasMatch+" THEN 650 WHEN "+authorExact+" THEN 450 WHEN "+authorContains+" THEN 300 WHEN "+categoryExact+" THEN 120 WHEN "+categoryContains+" THEN 80 WHEN "+tagExact+" THEN 100 WHEN "+tagContains+" THEN 60 ELSE 0 END";
                scores.add(score);clauses.add("("+score+")>0");
            }
        }
        return new Sql(String.join(" AND ",clauses),scores.isEmpty()?"0":String.join(" + ",scores),values);
    }
    private static String contains(String column,String parameter,boolean exact){return "EXISTS(SELECT 1 FROM jsonb_array_elements_text("+column+") t(value) WHERE "+(exact?"library_search_key(value)="+parameter:"strpos(library_search_key(value),"+parameter+")>0")+")";}
    private static String key(String s){return Normalizer.normalize(Objects.toString(s,""),Normalizer.Form.NFKC).toLowerCase(Locale.ROOT).replaceAll("[《》〈〉]","").replaceAll("\\s+"," ").strip();}
    private static List<String> terms(List<String> input){if(input==null)return List.of();if(input.size()>50)throw new IllegalArgumentException("筛选项过多");return input.stream().map(LibraryQueryService::key).filter(s->!s.isBlank()).distinct().toList();}
    private List<String> strings(String raw)throws SQLException{try{return json.readValue(raw,new TypeReference<List<String>>(){});}catch(Exception bad){throw new SQLException("摘要数据无效");}}
    private AssetSummaryDTO summary(ResultSet r,int index)throws SQLException{
        var authors=strings(r.getString("author_names"));var created=r.getTimestamp("created_at");
        return AssetSummaryDTO.builder().id(r.getObject("id",UUID.class)).title(r.getString("title")).readingStatus(r.getString("reading_status"))
                .createdAt(created==null?null:created.toLocalDateTime()).coverUrl(r.getString("cover_url")).mediaType(r.getString("media_type"))
                .publishYear(r.getObject("publish_year",Integer.class)).authors(String.join("、",authors)).authorNames(authors)
                .seriesName(r.getString("series_name")).wordCount(r.getObject("word_count",Long.class)).completionStatus(r.getString("completion_status"))
                .categoryNames(strings(r.getString("category_names"))).tagNames(strings(r.getString("tag_names"))).coverProxyUrl(r.getString("cover_proxy_url")).build();
    }
}
