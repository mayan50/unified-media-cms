package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.dto.AssetUpdateFullRequest;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;
import java.util.function.Consumer;

/** Shared draft merge for registration and later updates; caller holds the work lock. */
@Service
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class BookDraftMetadataWriter {
    private final BookVersionMetadataService metadata;

    public void merge(AssetContentVersion version,AssetDraft draft,MediaDetailDraft detail,boolean manual) {
        var request=new AssetUpdateFullRequest();
        Set<String> locks=version.getLockedFields();
        if(draft!=null) {
            if(draft.getAliases()!=null&&allowed("aliases",locks,manual)) {
                var names=new LinkedHashSet<String>();
                if(!manual)names.addAll(version.getAliases());
                names.addAll(draft.getAliases());request.setAliases(new ArrayList<>(names));
            }
            assign("title",draft.getTitle(),locks,manual,request::setTitle);
            assign("summary",draft.getSummary(),locks,manual,request::setSummary);
            assign("originalTitle",draft.getOriginalTitle(),locks,manual,request::setOriginalTitle);
            assign("tagline",draft.getTagline(),locks,manual,request::setTagline);
            assign("publishYear",draft.getPublishYear(),locks,manual,request::setPublishYear);
            if(!draft.getPendingTagNames().isEmpty() && allowed("tags",locks,manual)) {
                var names=new LinkedHashSet<String>();
                if(!manual) version.getTags().forEach(t->names.add(t.getName()));
                names.addAll(draft.getPendingTagNames());request.setTagNames(new ArrayList<>(names));
            }
            if(!draft.getPendingCategoryNames().isEmpty() && allowed("categories",locks,manual)) {
                var names=new LinkedHashSet<String>();
                if(!manual) version.getCategories().forEach(c->names.add(c.getName()+"|"+c.getMediaType()));
                names.addAll(draft.getPendingCategoryNames());request.setCategoryNames(new ArrayList<>(names));
            }
            if(!draft.getPendingCreators().isEmpty()) {
                var creators=new EnumMap<CreatorRole,List<String>>(CreatorRole.class);
                creators.put(CreatorRole.AUTHOR,new ArrayList<>(version.getAuthors()));
                if(version.getTranslator()!=null&&!version.getTranslator().isBlank()) creators.put(CreatorRole.TRANSLATOR,List.of(version.getTranslator()));
                version.getContributors().forEach(c->creators.computeIfAbsent(BookVersionRelationsService.role(c.role()),k->new ArrayList<>()).add(c.name()));
                draft.getPendingCreators().forEach((role,names)->{
                    String key=role==CreatorRole.AUTHOR?"author":role==CreatorRole.TRANSLATOR?"translator":"creators";
                    if(allowed(key,locks,manual)) creators.put(role,new ArrayList<>(names));
                });
                request.setCreators(creators.entrySet().stream().flatMap(e->e.getValue().stream()
                        .map(name->new AssetUpdateFullRequest.CreatorRef(name,e.getKey().name()))).toList());
            }
            if(!draft.getPendingExternalIds().isEmpty() && allowed("externalIds",locks,manual)) {
                var ids=new ArrayList<AssetUpdateFullRequest.ExternalIdRef>();
                version.getExternalIdentifiers().forEach(e->ids.add(new AssetUpdateFullRequest.ExternalIdRef(e.source(),e.identifier())));
                // Preserve the dedicated ISBN if this command only adds another identifier.
                if(version.getIsbn()!=null&&!version.getIsbn().isBlank()) ids.add(new AssetUpdateFullRequest.ExternalIdRef("isbn",version.getIsbn()));
                draft.getPendingExternalIds().stream().filter(e->!BookVersionMetadataService.isIsbnSource(e.get("source"))
                        || allowed("isbn",locks,manual)).forEach(e->ids.add(new AssetUpdateFullRequest.ExternalIdRef(e.get("source"),e.get("identifier"))));
                request.setExternalIds(ids);
            }
        }
        if(detail instanceof BookDetailDraft book) {
            assign("subtitle",book.getSubtitle(),locks,manual,request::setSubtitle);
            assign("publisher",book.getPublisher(),locks,manual,request::setPublisher);
            assign("publishedDate",book.getPublishedDate(),locks,manual,request::setPublishedDate);
            assign("language",book.getLanguage(),locks,manual,request::setLanguage);
            assign("pages",book.getPages(),locks,manual,request::setPages);
            assign("seriesName",book.getSeriesName(),locks,manual,request::setSeriesName);
            assign("seriesNumber",book.getSeriesNumber(),locks,manual,request::setSeriesNumber);
            assign("totalBooks",book.getTotalBooks(),locks,manual,request::setTotalBooks);
            assign("completionStatus",book.getCompletionStatus(),locks,manual,request::setCompletionStatus);
            assign("rating",book.getRating(),locks,manual,request::setRating);
            if(book.getExtraData()!=null) {
                var extras=new LinkedHashMap<String,Object>(version.getExtraData());
                book.getExtraData().forEach((key,value)->{
                    if(allowed(key,locks,manual)) {
                        if("translator".equals(key)) request.setTranslator(text(value));
                        else if("isbn".equals(key)) request.setIsbn(text(value));
                        else if(BookTaxonomy.SOURCES.equals(key)) extras.put(key,BookTaxonomy.mergeSources(extras.get(key),value));
                        else if(!"publishedDateText".equals(key)) extras.put(key,value);
                    }
                });
                version.setExtraData(extras);
            }
        }
        metadata.update(version,request,true);
        if(draft!=null && allowed("externalIds",locks,manual)) {
            var identifiers=new ArrayList<>(version.getExternalIdentifiers());
            for(var pending:draft.getPendingExternalIds()) {
                if(BookVersionMetadataService.isIsbnSource(pending.get("source"))) continue;
                for(int i=0;i<identifiers.size();i++) {
                    var old=identifiers.get(i);
                    if(Objects.equals(old.source(),pending.get("source")) && Objects.equals(old.identifier(),pending.get("identifier")))
                        identifiers.set(i,new AssetContentVersion.Identifier(old.source(),old.identifier(),
                                pending.get("url")!=null ? pending.get("url") : old.url(),old.metadata()));
                }
            }
            version.setExternalIdentifiers(identifiers);
        }
        // Existing locks remain. Only explicit manual commands create persistent locks.
        if(manual) {
            if(draft!=null) version.getLockedFields().addAll(draft.getLockedFields());
            if(detail instanceof BookDetailDraft book) version.getLockedFields().addAll(book.getLockedFields());
        }
    }
    private static String text(Object value) {
        if(value==null) return null;
        if(!(value instanceof String text)) throw new IllegalArgumentException("版本资料格式无效");
        return text;
    }
    private static boolean allowed(String key,Set<String> locks,boolean manual) { return manual || !locks.contains(key); }
    private static <T> void assign(String key,T value,Set<String> locks,boolean manual,Consumer<T> setter) {
        if(value!=null && allowed(key,locks,manual)) setter.accept(value);
    }
}
