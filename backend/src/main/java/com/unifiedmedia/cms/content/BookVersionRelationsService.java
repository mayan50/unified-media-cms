package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.dto.AssetUpdateFullRequest;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.pipeline.core.BookTaxonomy;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Version associations share dictionaries, never a mutable work's selected associations. */
@Service
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class BookVersionRelationsService {
    private final TagRepository tags;
    private final CategoryRepository categories;
    private final AssetCreatorRepository assetCreators;
    private final CreatorRepository creators;
    private final ExternalIdRepository identifiers;

    public void update(BookMetadataAccess version, AssetUpdateFullRequest request) {
        update(version,request,false);
    }

    public void update(BookMetadataAccess version, AssetUpdateFullRequest request, boolean normalizeTaxonomy) {
        if (request.getTagIds()!=null || request.getTagNames()!=null)
            replaceTags(version,request.getTagIds(),request.getTagNames(),normalizeTaxonomy);
        if (request.getCategoryIds()!=null || request.getCategoryNames()!=null)
            replaceCategories(version,request.getCategoryIds(),request.getCategoryNames(),normalizeTaxonomy);
        if (request.getCreators()!=null) version.setContributors(request.getCreators().stream()
                .filter(c->c.getName()!=null && !c.getName().isBlank())
                .map(c->new AssetContentVersion.Contributor(c.getName(),role(c.getRole()).name()))
                .filter(c->!Set.of("AUTHOR","TRANSLATOR").contains(c.role())).distinct().toList());
        if (request.getExternalIds()!=null) version.setExternalIdentifiers(request.getExternalIds().stream()
                .map(e->version.getExternalIdentifiers().stream()
                        .filter(old->Objects.equals(old.source(),e.getSource()) && Objects.equals(old.identifier(),e.getIdentifier()))
                        .findFirst().orElseGet(()->identifier(e.getSource(),e.getIdentifier(),null,Map.of())))
                .filter(e->!BookVersionMetadataService.isIsbnSource(e.source())).distinct().toList());
    }

    public void initialize(BookMetadataAccess version, Asset owner, ResolvedMetadata metadata, boolean first) {
        var rawTags=value(metadata,"tags");
        if (rawTags!=null) replaceTags(version,null,names(rawTags),!metadata.fields().get("tags").locked());
        else if (first) version.getTags().addAll(owner.getTags());
        var rawCategories=value(metadata,"categories");
        if (rawCategories!=null) replaceCategories(version,null,names(rawCategories),!metadata.fields().get("categories").locked());
        else if (first) version.getCategories().addAll(owner.getCategories());
        var rawCreators=value(metadata,"creators");
        if (rawCreators!=null) {
            var supplied=objects(rawCreators).stream().map(c->new AssetContentVersion.Contributor(
                    required(c.get("name")),role(required(c.get("role"))).name())).distinct().toList();
            version.setContributors(supplied.stream().filter(c->!Set.of("AUTHOR","TRANSLATOR").contains(c.role())).toList());
            if (value(metadata,"author")==null) version.setAuthors(supplied.stream().filter(c->"AUTHOR".equals(c.role())).map(AssetContentVersion.Contributor::name).toList());
            var translators=supplied.stream().filter(c->"TRANSLATOR".equals(c.role())).map(AssetContentVersion.Contributor::name).toList();
            if (version.getTranslator()==null && !translators.isEmpty()) version.setTranslator(String.join("、",translators));
        }
        else if (first) version.setContributors(assetCreators.findByAssetId(owner.getId()).stream()
                .filter(c->c.getRole()!=CreatorRole.AUTHOR && c.getRole()!=CreatorRole.TRANSLATOR)
                .map(c->new AssetContentVersion.Contributor(creators.findById(c.getCreatorId()).orElseThrow().getName(),c.getRole().name())).toList());
        var rawIds=value(metadata,"externalIds");
        if (rawIds!=null) {
            var supplied=objects(rawIds).stream().map(e->identifier(required(e.get("source")),required(e.get("identifier")),
                    optional(e.get("url")),metadata(e.get("metadata")))).distinct().toList();
            version.setExternalIdentifiers(supplied.stream().filter(e->!BookVersionMetadataService.isIsbnSource(e.source())).toList());
            var isbns=supplied.stream().filter(e->BookVersionMetadataService.isIsbnSource(e.source())).map(AssetContentVersion.Identifier::identifier).distinct().toList();
            if (version.getIsbn()==null && !isbns.isEmpty()) version.setIsbn(String.join("、",isbns));
        }
        else if (first) version.setExternalIdentifiers(identifiers.findByAssetId(owner.getId()).stream()
                .filter(e->!BookVersionMetadataService.isIsbnSource(e.getSource()))
                .map(e->identifier(e.getSource(),e.getIdentifier(),e.getUrl(),e.getMetadata()==null?Map.of():e.getMetadata())).toList());
    }

    private void replaceTags(BookMetadataAccess version,List<String> ids,List<String> names,boolean normalizeTaxonomy) {
        var result=new LinkedHashSet<Tag>();
        if (ids!=null) for (String id:ids) result.add(tags.findById(uuid(id)).orElseThrow(()->new IllegalArgumentException("标签已不存在")));
        var knownTags = !normalizeTaxonomy || names == null || names.isEmpty() ? List.<String>of() : tags.findAll().stream().map(Tag::getName).toList();
        if (names!=null) for (String raw:normalizeTaxonomy ? BookTaxonomy.normalize(names,knownTags,false) : names) {
            String name=required(raw).trim();
            result.add(tags.findByName(name).orElseGet(()->tags.save(Tag.builder().name(name).build())));
        }
        version.getTags().clear();version.getTags().addAll(result);
    }
    private void replaceCategories(BookMetadataAccess version,List<String> ids,List<String> names,boolean normalizeTaxonomy) {
        var result=new LinkedHashSet<Category>();
        if (ids!=null) for(String id:ids) result.add(categories.findById(uuid(id)).orElseThrow(()->new IllegalArgumentException("分类已不存在")));
        var knownCategories = !normalizeTaxonomy || names == null || names.isEmpty() ? List.<Category>of() : categories.findAll();
        if (names!=null) for(String raw:names) {
            String[] parts=required(raw).trim().split("\\|",-1);
            if (parts.length>2 || parts[0].isBlank() || parts.length==2 && parts[1].isBlank())
                throw new IllegalArgumentException("分类资料格式无效");
            String type=parts.length==2?parts[1].trim():"BOOK";
            String name=normalizeTaxonomy && "BOOK".equals(type) ? BookTaxonomy.normalize(List.of(parts[0].trim()),
                    knownCategories.stream().filter(c->type.equals(c.getMediaType())).map(Category::getName).toList(),false).get(0) : parts[0].trim();
            result.add(categories.findByNameAndMediaType(name,type).orElseGet(()->categories.save(Category.builder().name(name).mediaType(type).build())));
        }
        version.getCategories().clear();version.getCategories().addAll(result);
    }
    private static UUID uuid(String value) {
        try { return UUID.fromString(value); }
        catch (RuntimeException invalid) { throw new IllegalArgumentException("标签或分类标识无效"); }
    }
    private static AssetContentVersion.Identifier identifier(String source,String id,String url,Map<String,Object> metadata) {
        return new AssetContentVersion.Identifier(required(source),required(id),url,metadata);
    }
    private static Object value(ResolvedMetadata metadata,String key) { return metadata==null||metadata.fields().get(key)==null?null:metadata.fields().get(key).value(); }
    private static String required(Object raw) {
        if (!(raw instanceof String text) || text.isBlank()) throw new IllegalArgumentException("版本关联资料格式无效");
        return text;
    }
    private static String optional(Object raw) { return raw==null?null:required(raw); }
    static CreatorRole role(String raw) {
        if (raw==null || raw.isBlank()) return CreatorRole.AUTHOR;
        String normalized=raw.trim();
        for(var role:CreatorRole.values()) if(role.name().equalsIgnoreCase(normalized)
                || role.getLabel().equals(normalized) || role.getAliases().contains(normalized.toLowerCase(Locale.ROOT))) return role;
        throw new IllegalArgumentException("贡献者角色无效");
    }
    private static List<String> names(Object raw) {
        if (!(raw instanceof List<?> list)) throw new IllegalArgumentException("版本关联资料必须为列表");
        return list.stream().map(BookVersionRelationsService::required).distinct().toList();
    }
    private static List<Map<String,Object>> objects(Object raw) {
        if (!(raw instanceof List<?> list)) throw new IllegalArgumentException("版本关联资料必须为列表");
        return list.stream().map(BookVersionRelationsService::metadata).toList();
    }
    private static Map<String,Object> metadata(Object raw) {
        if (raw==null) return Map.of();
        if (!(raw instanceof Map<?,?> map) || map.keySet().stream().anyMatch(k->!(k instanceof String)))
            throw new IllegalArgumentException("版本关联扩展资料格式无效");
        try {
            var mapper=new com.fasterxml.jackson.databind.ObjectMapper();
            return mapper.readValue(mapper.writeValueAsBytes(map),new com.fasterxml.jackson.core.type.TypeReference<LinkedHashMap<String,Object>>() {});
        } catch(java.io.IOException invalid) { throw new IllegalArgumentException("版本关联扩展资料格式无效"); }
    }
}
