package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.*;
import com.unifiedmedia.cms.content.AuthorProfileStore;
import com.unifiedmedia.cms.pipeline.core.AuthorProfiles;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.plugin.PluginRuntimeGate;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

@Service @RequiredArgsConstructor
public class AuthorService {
    private final LibraryQueryService library;
    private final AuthorProfileStore profiles;
    private final JdbcTemplate jdbc;
    private final ObjectMapper json;
    private final Pf4jPluginManager plugins;
    private final PluginRuntimeGate runtime;
    @Transactional(readOnly=true)
    public AuthorDetailResponse detail(String name){return detail(name,0,30);}
    @Transactional(readOnly=true)
    public AuthorDetailResponse detail(String name,int page,int size) {
        validate(name);
        var works=library.search(new LibraryQueryService.Query("",List.of(),List.of(),name,"BOOK",null,null,"title","asc",page,size,null));
        var display=references(name).stream().map(profiles::display).toList();
        return new AuthorDetailResponse(name.strip(),display,works.items(),works.total(),page,size);
    }
    public record Refresh(AuthorDetailResponse detail,int updated,int failed) {}
    /** Explicit refresh alone bypasses source caches. No paid search or AI and no work metadata mutation. */
    public Refresh refresh(String name,int page,int size) {
        validate(name);if(page<0||size<1||size>100)throw new IllegalArgumentException("分页范围无效");
        return runtime.call(()->{
            var capabilities=plugins.captureAuthorProfiles();int updated=0,failed=0;
            for(var reference:references(name)) {
                var capability=capabilities.get(reference.get("source"));var id=reference.get("sourceId");
                if(capability==null||id==null){failed++;continue;}
                try {
                    var values=AuthorProfiles.read(List.of(capability.provider().lookupAuthor(reference.get("name"),id,MetadataLookupCache.none(),()->{})));
                    var value=values.stream().filter(p->Objects.equals(p.get("source"),reference.get("source"))&&Objects.equals(p.get("sourceId"),id)
                            &&AuthorProfiles.nameKey(p.get("name")).equals(AuthorProfiles.nameKey(reference.get("name")))
                            &&Objects.equals(p.get("profileVersion"),capability.provider().profileVersion())).findFirst();
                    if(value.isEmpty()){failed++;continue;}
                    boolean avatarFailed=profiles.refresh(value.get(),()->{});updated++;if(avatarFailed)failed++;
                }catch(RuntimeException unavailable){failed++;}
            }
            return new Refresh(detail(name,page,size),updated,failed);
        });
    }
    private List<Map<String,String>> references(String name) {
        var rows=jdbc.query("""
            SELECT p::text FROM book_work_metadata w JOIN library_asset_summaries l ON l.id=w.asset_id
            CROSS JOIN LATERAL jsonb_array_elements(CASE WHEN jsonb_typeof(w.extra_data->'authorProfiles')='array' THEN w.extra_data->'authorProfiles' ELSE '[]'::jsonb END) p
            WHERE library_search_key(p->>'name')=library_search_key(?)
            AND EXISTS(SELECT 1 FROM jsonb_array_elements_text(w.authors) n(value) WHERE library_search_key(n.value)=library_search_key(?))
            ORDER BY w.asset_id
            """,(r,n)->{try{return json.readValue(r.getString(1),Map.class);}catch(Exception bad){return Map.of();}},name,name);
        return AuthorProfiles.read(rows);
    }
    private static void validate(String name){if(name==null||name.isBlank()||name.length()>200)throw new IllegalArgumentException("作者名无效");}
}
