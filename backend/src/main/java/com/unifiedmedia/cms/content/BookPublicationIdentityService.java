package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.util.*;

/** Exact source identity and checksum-valid ISBN, never a title/author similarity match. */
@Service @RequiredArgsConstructor
public class BookPublicationIdentityService {
    private final AssetContentVersionRepository versions;
    private final JdbcTemplate jdbc;
    public record Identifier(String source,String value){}

    public List<Identifier> identifiers(ResolvedMetadata metadata) {
        var result=new ArrayList<Identifier>();
        if(metadata==null)return result;
        var ids=metadata.fields().get("externalIds");
        if(ids!=null && ids.value() instanceof List<?> list) for(Object item:list)
            if(item instanceof Map<?,?> map && map.get("source") instanceof String source && map.get("identifier") instanceof String value)
                result.add(new Identifier(source,value));
        var isbn=metadata.fields().get("isbn");
        if(isbn!=null && isbn.value() instanceof String value)result.add(new Identifier("isbn",value));
        return result;
    }
    public List<Identifier> identifiers(ScraperSearchResult result) {
        var ids=new ArrayList<Identifier>();ids.add(new Identifier(result.getSource(),result.getExternalId()));
        result.getAssetDraft().getPendingExternalIds().forEach(id->ids.add(new Identifier(id.get("source"),id.get("identifier"))));
        if(result.getDetailDraft() instanceof BookDetailDraft book && book.getExtraData()!=null && book.getExtraData().get("isbn") instanceof String isbn)
            ids.add(new Identifier("isbn",isbn));
        return ids;
    }
    @Transactional(propagation=Propagation.MANDATORY)
    public void lockIdentities(List<Identifier> identifiers) {
        identifiers.stream().map(this::key).filter(Objects::nonNull).distinct().sorted()
                .forEach(key->jdbc.queryForList("SELECT pg_advisory_xact_lock(hashtextextended(?,0))",key));
    }
    public Set<UUID> owners(List<Identifier> identifiers) {
        var matches=new LinkedHashSet<UUID>();
        for(var id:identifiers) {
            if(key(id)==null)continue;
            if(BookVersionMetadataService.isIsbnSource(id.source())) {
                String isbn=canonicalIsbn(id.value());
                var alternatives=new ArrayList<>(List.of(isbn));
                if(isbn.startsWith("978")) {
                    String stem=isbn.substring(3,12);int sum=0;
                    for(int i=0;i<9;i++)sum+=(10-i)*(stem.charAt(i)-'0');
                    int check=(11-sum%11)%11;alternatives.add(stem+(check==10?"X":Integer.toString(check)));
                }
                String placeholders=String.join(",",Collections.nCopies(alternatives.size(),"?"));
                matches.addAll(jdbc.queryForList("SELECT m.asset_id FROM book_work_metadata m JOIN assets a ON a.id=m.asset_id WHERE a.media_type='BOOK' AND regexp_replace(upper(m.isbn),'[[:space:]-]','','g') IN ("+placeholders+")",UUID.class,alternatives.toArray()));
            } else matches.addAll(versions.findOwnersByIdentifier(id.source(),id.value()));
        }
        return matches;
    }
    private String key(Identifier id) {
        if(id==null || id.source()==null || id.source().isBlank() || id.value()==null || id.value().isBlank())return null;
        if(BookVersionMetadataService.isIsbnSource(id.source())) {
            String isbn=canonicalIsbn(id.value());return isbn==null?null:"book-isbn:"+isbn;
        }
        return "book-source:"+id.source()+":"+id.value();
    }
    public static String canonicalIsbn(String raw) {
        return com.unifiedmedia.cms.pipeline.core.BookIsbn.canonical(raw);
    }
}
