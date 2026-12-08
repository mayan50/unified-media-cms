package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.dto.AssetUpdateFullRequest;
import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.AssetContentVersion;
import com.unifiedmedia.cms.entity.BookDetail;
import com.unifiedmedia.cms.entity.BookMetadataAccess;
import com.unifiedmedia.cms.entity.BookWorkMetadata;
import com.unifiedmedia.cms.repository.BookWorkMetadataRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** Work-owned bibliographic data, independent of the selected body and its bytes. */
@Service
@RequiredArgsConstructor
public class BookVersionMetadataService {
    private final AssetContentVersionRepository versions;
    private final BookWorkMetadataRepository workMetadata;
    private final AssetRepository assets;
    private final com.unifiedmedia.cms.repository.BookDetailRepository details;
    private final com.unifiedmedia.cms.repository.AssetCreatorRepository creators;
    private final com.unifiedmedia.cms.repository.CreatorRepository creatorNames;
    private final com.unifiedmedia.cms.repository.ExternalIdRepository identifiers;
    private final BookVersionRelationsService relations;
    private final BookVersionSourceDataService sourceData;
    private final BookConversionRefreshQueue conversionRefresh;
    private final com.unifiedmedia.cms.repository.AssetAttachmentRepository attachments;
    private final com.unifiedmedia.cms.content.cover.BookCoverRefreshQueue coverRefresh;

    public AssetContentVersion selected(Asset owner) {
        if (owner.getSelectedContentVersionId()==null) {
            if (!versions.findByAssetIdOrderByCreatedAtAsc(owner.getId()).isEmpty())
                throw new IllegalStateException("作品选用版本缺失，请重新选用版本");
            return null;
        }
        return versions.findById(owner.getSelectedContentVersionId())
                .filter(v -> owner.getId().equals(v.getAssetId()))
                .orElseThrow(() -> new IllegalStateException("选用版本归属无效"));
    }
    public AssetContentVersion explicit(Asset owner,java.util.UUID versionId) {
        return versions.findById(versionId).filter(v->owner.getId().equals(v.getAssetId()))
                .orElseThrow(()->new IllegalArgumentException("指定版本不存在或不属于此作品"));
    }

    public BookMetadataAccess data(Asset owner,AssetContentVersion body) {
        return body!=null?body.getMetadata():workMetadata.findById(owner.getId()).orElse(null);
    }

    /** Called under the owner lock for a metadata-only work, not for transient task drafts. */
    @Transactional(propagation=Propagation.MANDATORY)
    public BookWorkMetadata ensure(Asset owner) {
        return workMetadata.findById(owner.getId()).orElseGet(()->{
            var row=new BookWorkMetadata();row.setAssetId(owner.getId());
            row.setTitle(owner.getTitle());row.setSummary(owner.getSummary());row.setOriginalTitle(owner.getOriginalTitle());
            row.setTagline(owner.getTagline());row.setPublishYear(owner.getPublishYear());
            row.setTags(new java.util.LinkedHashSet<>(owner.getTags()));row.setCategories(new java.util.LinkedHashSet<>(owner.getCategories()));
            row.setLockedFields(new java.util.LinkedHashSet<>(owner.getLockedFields()));
            var names=new java.util.ArrayList<String>();var others=new java.util.ArrayList<AssetContentVersion.Contributor>();
            for(var c:creators.findByAssetId(owner.getId())) {
                var name=creatorNames.findById(c.getCreatorId()).orElseThrow().getName();
                if(c.getRole()==com.unifiedmedia.cms.pipeline.core.CreatorRole.AUTHOR) names.add(name);
                else if(c.getRole()==com.unifiedmedia.cms.pipeline.core.CreatorRole.TRANSLATOR) row.setTranslator(name);
                else others.add(new AssetContentVersion.Contributor(name,c.getRole().name()));
            }
            row.setAuthors(names);row.setContributors(others);
            var ids=new java.util.ArrayList<AssetContentVersion.Identifier>();
            for(var e:identifiers.findByAssetId(owner.getId())) {
                if(isIsbnSource(e.getSource())) row.setIsbn(e.getIdentifier());
                else ids.add(new AssetContentVersion.Identifier(e.getSource(),e.getIdentifier(),e.getUrl(),java.util.Map.of()));
            }
            row.setExternalIdentifiers(ids);
            details.findByAssetId(owner.getId()).ifPresent(b->{
                // Bootstrap the single work authority without dropping legacy detail field locks.
                row.getLockedFields().addAll(b.getLockedFields());
                row.setSubtitle(b.getSubtitle());row.setSeriesName(b.getSeriesName());row.setSeriesNumber(b.getSeriesNumber());
                row.setTotalBooks(b.getTotalBooks());row.setRating(b.getRating());row.setPublisher(b.getPublisher());row.setLanguage(b.getLanguage());
                row.setPublishedDate(b.getPublishedDate()==null?null:b.getPublishedDate().toString());row.setPages(b.getPages());row.setCompletionStatus(b.getCompletionStatus());
                row.setExtraData(new java.util.LinkedHashMap<>(b.getExtraData()));
                if(row.getTranslator()==null) row.setTranslator((String)b.getExtraData().get("translator"));
                if(row.getIsbn()==null) row.setIsbn((String)b.getExtraData().get("isbn"));
            });
            attachments.findByAssetId(owner.getId()).stream().filter(a->"COVER".equals(a.getAttachmentRole())&&Boolean.TRUE.equals(a.getIsPrimary()))
                    .findFirst().ifPresent(a->row.setCoverAttachmentId(a.getId()));
            return workMetadata.saveAndFlush(row);
        });
    }

    /** Detached display/editor view; work columns are not a second version authority. */
    public Asset displayAsset(Asset owner) {
        var version=selected(owner);
        return displayAsset(owner,version);
    }
    public Asset displayAsset(Asset owner,AssetContentVersion version) {
        var data=data(owner,version);
        if (data==null) return owner;
        var display=new Asset();org.springframework.beans.BeanUtils.copyProperties(owner,display);
        display.setTitle(data.getTitleOverride());display.setSummary(data.getSummaryOverride());
        display.setAliases(data.getAliases());display.setOriginalTitle(data.getOriginalTitle());display.setTagline(data.getTagline());
        display.setPublishYear(data.getPublishYear());
        display.setLockedFields(new java.util.LinkedHashSet<>(data.getLockedFields()));
        display.setCoverUrl(data.getCoverAttachmentId()==null?null:attachments.findById(data.getCoverAttachmentId())
                .filter(a->owner.getId().equals(a.getAsset().getId()) && "COVER".equals(a.getAttachmentRole()))
                .orElseThrow(()->new IllegalStateException("版本封面归属无效")).getVfsUri());
        display.setTags(new java.util.LinkedHashSet<>(data.getTags()));
        display.setCategories(new java.util.LinkedHashSet<>(data.getCategories()));
        return display;
    }

    /** Caller holds the work row lock and commits all manual edits in one transaction. */
    @Transactional(propagation=Propagation.MANDATORY)
    public boolean updateSelected(Asset owner, AssetUpdateFullRequest request) {
        var version=request.getContentVersionId()==null?selected(owner):explicit(owner,request.getContentVersionId());
        if (version==null) {
            if(!"BOOK".equals(owner.getMediaType())) return false;
            var shared=ensure(owner);
            update(shared,request);return true;
        }
        update(version,request);
        return true;
    }

    /** Explicit-version boundary for commands; selection is never used as a task locator. */
    @Transactional(propagation=Propagation.MANDATORY)
    public void update(BookMetadataAccess version, AssetUpdateFullRequest request) {
        update(version,request,false);
    }

    @Transactional(propagation=Propagation.MANDATORY)
    public void update(BookMetadataAccess version, AssetUpdateFullRequest request, boolean normalizeTaxonomy) {
        var before=conversionFields(version);
        var beforeCover=java.util.Arrays.asList(version.getTitleOverride(),java.util.List.copyOf(version.getAuthors()));
        if(request.getExpectedRowVersion()!=null && request.getExpectedRowVersion()!=version.getRowVersion())
            throw new IllegalStateException("版本资料已变化，请刷新后重新确认");
        if(request.getLockedFields()!=null) {
            version.setLockedFields(parseLocks(request.getLockedFields()));
        }
        if (request.getTitle()!=null) {
            if (request.getTitle().isBlank() || request.getTitle().length()>8192)
                throw new IllegalArgumentException("版本书名不能为空，且不能超过8192字");
            version.setTitleOverride(request.getTitle());
        }
        if (request.getSummary()!=null) version.setSummaryOverride(request.getSummary());
        if(request.getAliases()!=null) {
            if(request.getAliases().size()>32)throw new IllegalArgumentException("别名最多32个");
            var aliases=new java.util.LinkedHashSet<String>();
            for(String alias:request.getAliases()) {
                if(alias==null||alias.isBlank()||alias.length()>250||alias.codePoints().anyMatch(Character::isISOControl))throw new IllegalArgumentException("别名不能为空或超过250字");
                String value=alias.strip();
                if(!value.equals(version.getTitleOverride()))aliases.add(value);
            }
            version.setAliases(new java.util.ArrayList<>(aliases));
        }
        if (request.getOriginalTitle()!=null) version.setOriginalTitle(request.getOriginalTitle());
        if (request.getTagline()!=null) version.setTagline(request.getTagline());
        if (request.getPublishYear()!=null) version.setPublishYear(request.getPublishYear());
        if (request.getSubtitle()!=null) version.setSubtitle(request.getSubtitle());
        if (request.getSeriesName()!=null) version.setSeriesName(request.getSeriesName());
        if (request.getSeriesNumber()!=null) version.setSeriesNumber(request.getSeriesNumber());
        if (request.getTotalBooks()!=null) version.setTotalBooks(request.getTotalBooks());
        if (request.getRating()!=null) version.setRating(request.getRating());
        if (request.getCreators()!=null) version.setAuthors(request.getCreators().stream()
                .filter(r->BookVersionRelationsService.role(r.getRole())
                        ==com.unifiedmedia.cms.pipeline.core.CreatorRole.AUTHOR)
                .map(AssetUpdateFullRequest.CreatorRef::getName).filter(n->n!=null&&!n.isBlank())
                .distinct().toList());
        if (request.getPublisher()!=null) version.setPublisher(request.getPublisher());
        if (request.getLanguage()!=null) version.setLanguage(request.getLanguage());
        if (request.getTranslator()!=null) version.setTranslator(request.getTranslator());
        else if (request.getCreators()!=null) version.setTranslator(request.getCreators().stream()
                .filter(r->BookVersionRelationsService.role(r.getRole())
                        ==com.unifiedmedia.cms.pipeline.core.CreatorRole.TRANSLATOR)
                .map(AssetUpdateFullRequest.CreatorRef::getName).filter(n->n!=null&&!n.isBlank())
                .distinct().collect(java.util.stream.Collectors.joining("、")));
        if (request.getIsbn()!=null) version.setIsbn(request.getIsbn());
        else if (request.getExternalIds()!=null) version.setIsbn(request.getExternalIds().stream()
                .filter(r->isIsbnSource(r.getSource())).map(AssetUpdateFullRequest.ExternalIdRef::getIdentifier)
                .filter(n->n!=null&&!n.isBlank()).distinct().collect(java.util.stream.Collectors.joining("、")));
        if (request.getPublishedDate()!=null) version.setPublishedDate(request.getPublishedDate());
        if (request.getPages()!=null) version.setPages(request.getPages());
        if (request.getCompletionStatus()!=null) version.setCompletionStatus(request.getCompletionStatus());
        relations.update(version,request,normalizeTaxonomy);
        var shared=version instanceof AssetContentVersion body?body.getMetadata():(BookWorkMetadata)version;
        workMetadata.saveAndFlush(shared);
        var bodies=versions.findByAssetIdOrderByCreatedAtAsc(version.getAssetId());
        if(!beforeCover.equals(java.util.Arrays.asList(version.getTitleOverride(),java.util.List.copyOf(version.getAuthors())))) {
            coverRefresh.requestWork(version.getAssetId());
        }
        if(!before.equals(conversionFields(version))) bodies.forEach(body->conversionRefresh.request(body.getId()));
    }

    private java.util.List<Object> conversionFields(BookMetadataAccess version) {
        var fields=effectiveFields(version);
        return ConversionInputIdentity.EPUB_METADATA_FIELDS.stream().map(fields::get).toList();
    }

    /** Detached response projection: never mutate BookDetail while serving a read. */
    public BookDetail effectiveDetail(Asset owner, BookDetail common) {
        var version=selected(owner);
        return effectiveDetail(owner,common,version);
    }
    public BookDetail effectiveDetail(Asset owner,BookDetail common,AssetContentVersion version) {
        var data=data(owner,version);
        if (data==null) return common;
        var result=new BookDetail();
        if (common!=null) org.springframework.beans.BeanUtils.copyProperties(common,result);
        else result.setAssetId(owner.getId());
        result.setSubtitle(data.getSubtitle());
        result.setSeriesName(data.getSeriesName());
        result.setSeriesNumber(data.getSeriesNumber());
        result.setTotalBooks(data.getTotalBooks());
        result.setRating(data.getRating());
        result.setPublisher(data.getPublisher());
        result.setLanguage(data.getLanguage());
        result.setPages(data.getPages());
        result.setCompletionStatus(data.getCompletionStatus());
        result.setPublishedDate(null);
        if (data.getPublishedDate()!=null) {
            // Version dates may have only year/month precision. Keep the exact value in
            // effectiveFields; BookDetail's legacy LocalDate cannot represent that precision.
            try { result.setPublishedDate(java.time.LocalDate.parse(data.getPublishedDate())); }
            catch (java.time.format.DateTimeParseException incomplete) { result.setPublishedDate(null); }
        }
        result.setWordCount(version==null?null:(long)version.getNonWhitespaceCharCount());
        result.setChapterCount(version==null?null:version.getChapterCatalog().chapters().size());
        var extras=new java.util.HashMap<String,Object>(data.getExtraData());
        extras.remove("translator");extras.remove("isbn");extras.remove("publishedDateText");
        put(extras,"translator",data.getTranslator());
        put(extras,"isbn",data.getIsbn());
        put(extras,"publishedDateText",data.getPublishedDate());
        result.setExtraData(extras);
        result.setLockedFields(new java.util.LinkedHashSet<>(data.getLockedFields()));
        return result;
    }

    /** Version-owned values only. Missing data must never leak in from another version. */
    public java.util.Map<String,Object> effectiveFields(BookMetadataAccess version) {
        var out=new java.util.LinkedHashMap<String,Object>();
        put(out,"title",version.getTitleOverride());put(out,"summary",version.getSummaryOverride());
        put(out,"aliases",version.getAliases());put(out,"originalTitle",version.getOriginalTitle());put(out,"tagline",version.getTagline());
        put(out,"publishYear",version.getPublishYear());
        if (!version.getAuthors().isEmpty()) {put(out,"author",String.join("、",version.getAuthors()));put(out,"authors",java.util.List.copyOf(version.getAuthors()));}
        put(out,"publisher",version.getPublisher());put(out,"language",version.getLanguage());
        put(out,"translator",version.getTranslator());put(out,"isbn",version.getIsbn());
        put(out,"publishedDate",version.getPublishedDate());put(out,"pages",version.getPages());
        put(out,"completionStatus",version.getCompletionStatus());
        put(out,"subtitle",version.getSubtitle());put(out,"seriesName",version.getSeriesName());
        put(out,"seriesNumber",version.getSeriesNumber());put(out,"totalBooks",version.getTotalBooks());
        put(out,"rating",version.getRating());
        if (!version.getExtraData().isEmpty()) put(out,"extraData",BookMetadataValues.presentProperties(version.getExtraData()));
        if (!version.getTags().isEmpty()) put(out,"tags",version.getTags().stream().map(com.unifiedmedia.cms.entity.Tag::getName).sorted().toList());
        if (!version.getCategories().isEmpty()) put(out,"categories",version.getCategories().stream().map(com.unifiedmedia.cms.entity.Category::getName).sorted().toList());
        if (!version.getContributors().isEmpty()) put(out,"creators",version.getContributors().stream()
                .map(c->java.util.Map.of("name",c.name(),"role",c.role())).toList());
        if (!version.getExternalIdentifiers().isEmpty()) put(out,"externalIds",version.getExternalIdentifiers().stream().map(e->{
            var entry=new java.util.LinkedHashMap<String,Object>();
            entry.put("source",e.source());entry.put("identifier",e.identifier());
            if(e.url()!=null)entry.put("url",e.url());entry.put("metadata",e.metadata());return entry;
        }).toList());
        out.putAll(sourceData.fields(version));
        return java.util.Collections.unmodifiableMap(out);
    }
    public static boolean isIsbnSource(String source) {
        return source!=null&&java.util.Set.of("isbn","isbn10","isbn13")
                .contains(source.toLowerCase(java.util.Locale.ROOT));
    }
    public static java.util.Set<String> parseLocks(String raw) {
        if(raw.isBlank()) return new java.util.LinkedHashSet<>();
        try {
            var node=new com.fasterxml.jackson.databind.ObjectMapper().readTree(raw);
            if(node==null || !node.isArray()) throw new IllegalArgumentException();
            var locks=new java.util.LinkedHashSet<String>();
            for(var field:node) {
                if(!field.isTextual() || field.asText().isBlank()) throw new IllegalArgumentException();
                locks.add(field.asText());
            }
            return locks;
        } catch(java.io.IOException | IllegalArgumentException invalid) {
            throw new IllegalArgumentException("字段锁必须为非空字段名列表");
        }
    }
    private static void put(java.util.Map<String,Object> out,String field,Object value) { if(value!=null) out.put(field,value); }
}
