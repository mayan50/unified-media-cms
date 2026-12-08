package com.unifiedmedia.cms.content;

import com.fasterxml.jackson.annotation.JsonAutoDetect;
import com.fasterxml.jackson.annotation.PropertyAccessor;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.mapper.AssetDraftMapper;
import com.unifiedmedia.cms.pipeline.mapper.MediaDetailDraftMapper;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Pending inputs use their own live task drafts, not another edition's shared staging. */
@Service
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class TaskMetadataStagingService {
    private final PipelineTaskRepository tasks;
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final AssetDraftMapper assetMapper;
    private final MediaDetailDraftMapper detailMapper;
    private final com.unifiedmedia.cms.security.SensitiveConfigSanitizer sanitizer;
    private final TagRepository tags;
    private final CategoryRepository categories;
    private final PipelineRunRepository runs;
    private final TaskImageStagingService images;
    private static final ObjectMapper CODEC=new ObjectMapper()
            .setVisibility(PropertyAccessor.ALL,JsonAutoDetect.Visibility.NONE)
            .setVisibility(PropertyAccessor.FIELD,JsonAutoDetect.Visibility.ANY);

    public record Drafts(AssetDraft asset, BookDetailDraft book) {
        public Drafts { Objects.requireNonNull(asset); Objects.requireNonNull(book); }
    }

    public boolean needed(PipelineTask task,Asset owner) {
        if(task.getContentVersionId()!=null) return false;
        if(task.getWorkingMetadata()!=null || versions.existsByAssetId(owner.getId())) return true;
        var config=task.getRunId()==null?null:runs.findById(task.getRunId()).map(com.unifiedmedia.cms.entity.PipelineRun::getJobConfigsSnapshot).orElse(null);
        // Product ownership was always edition-based. Its identity in the frozen
        // snapshot also covers pending product runs created before the explicit scope
        // marker, without consulting mutable settings or rewriting their snapshots.
        return config!=null && ("TASK".equals(config.get(com.unifiedmedia.cms.pipeline.payload.PipelineKeys.METADATA_PERSISTENCE_SCOPE))
                || "novel-organizer".equals(config.get(com.unifiedmedia.cms.pipeline.payload.PipelineKeys.PRODUCT_ID)));
    }
    public Set<String> lockedFields(PipelineTask task) {
        if(task.getWorkingMetadata()==null) return Set.of();
        var state=task.getWorkingMetadata();
        if(!state.keySet().equals(Set.of("schemaVersion","asset","book")) || !Objects.equals(state.get("schemaVersion"),1))
            throw new IllegalStateException("任务暂存资料格式无效");
        Set<String> locks=new LinkedHashSet<>();
        for(String type:List.of("asset","book")) {
            if(!(state.get(type) instanceof Map<?,?> fields) || !(fields.get("lockedFields") instanceof List<?> values))
                throw new IllegalStateException("任务暂存字段锁格式无效");
            for(Object value:values) {
                if(!(value instanceof String field)||field.isBlank()) throw new IllegalStateException("任务暂存字段锁格式无效");
                locks.add(field);
            }
        }
        return locks;
    }

    /** Read-only task display. No selected-edition fallback and no raw staging JSON in the API. */
    public Map<String,Object> describe(PipelineTask task,Asset owner) {
        var restored=read(task,owner,null);
        var draft=restored.asset();var display=new Asset();org.springframework.beans.BeanUtils.copyProperties(owner,display);
        display.setTitle(draft.getTitle());display.setSummary(draft.getSummary());display.setTagline(draft.getTagline());
        display.setPublishYear(draft.getPublishYear());display.setAliases(draft.getAliases());display.setOriginalTitle(draft.getOriginalTitle());display.setCoverUrl(draft.getCoverUrl());
        display.setLockedFields(new LinkedHashSet<>(draft.getLockedFields()));display.setSelectedContentVersionId(null);
        var book=BookDetail.builder().assetId(owner.getId()).lockedFields(new LinkedHashSet<>()).extraData(new LinkedHashMap<>()).build();
        detailMapper.mergeManualDraftToEntity(restored.book(),book);
        var creators=new EnumMap<CreatorRole,List<String>>(CreatorRole.class);
        creators.putAll(draft.getCurrentCreators());creators.putAll(draft.getPendingCreators());
        var out=new LinkedHashMap<String,Object>();out.put("asset",display);out.put("bookDetail",book);out.put("contentVersionPending",true);
        out.put("creators",creators.entrySet().stream().flatMap(e->e.getValue().stream().map(name->
                new com.unifiedmedia.cms.dto.AssetDetailResponse.CreatorEntry("task:"+task.getId()+":"+e.getKey()+":"+name,name,e.getKey().name()))).toList());
        var tags=new LinkedHashSet<>(draft.getCurrentTags());tags.addAll(draft.getPendingTagNames());
        out.put("tags",tags.stream().map(name->new com.unifiedmedia.cms.dto.AssetDetailResponse.TagEntry("task:"+name,name)).toList());
        var categories=new LinkedHashSet<>(draft.getCurrentCategories());categories.addAll(draft.getPendingCategoryNames());
        out.put("categories",categories.stream().map(name->{
            String[] parts=name.split("\\|",2);
            return new com.unifiedmedia.cms.dto.AssetDetailResponse.CategoryEntry("task:"+name,parts[0],parts.length==2?parts[1]:"BOOK");
        }).toList());
        out.put("externalIds",draft.getPendingExternalIds().stream().map(e->new com.unifiedmedia.cms.dto.AssetDetailResponse.ExternalIdEntry(
                "task:"+task.getId()+":"+e.get("source"),e.get("source"),e.get("identifier"),null)).toList());
        return out;
    }

    /** Commit fixed-workflow drafts under the same task/owner locks used by body registration. */
    public Drafts commit(UUID taskId,UUID runId,UUID assetId,String fileName,Drafts incoming) {
        // Same execution lock order as body registration: task -> owner.
        var task=tasks.lockById(taskId).orElseThrow(()->new IllegalStateException("任务不存在"));
        var owner=assets.lockContentOwner(assetId).orElseThrow(()->new IllegalStateException("作品不存在"));
        if(!owner.getId().equals(task.getAssetId()) || !Objects.equals(runId,task.getRunId())
                || task.getContentVersionId()!=null) throw new IllegalStateException("任务资料归属已变化");
        var current=read(task,owner,fileName);
        if(Boolean.TRUE.equals(owner.getAutomationLocked())) {
            incoming=current;
        } else protectLocks(current,incoming);
        save(task,incoming.asset(),incoming.book());
        return incoming;
    }

    public void applyManual(PipelineTask task,Asset owner,AssetDraft supplied,MediaDetailDraft detail) {
        if(!owner.getId().equals(task.getAssetId()) || task.getContentVersionId()!=null)
            throw new IllegalStateException("任务资料归属已变化");
        var current=read(task,owner,null);
        // Existing manual mappers provide direct-write/lock semantics; temporary
        // detached entities are adapters, never persisted as common work records.
        var asset=new Asset();asset.setLockedFields(new LinkedHashSet<>());
        assetMapper.mergeManualDraftToEntity(current.asset(),asset);
        if(supplied!=null) assetMapper.mergeManualDraftToEntity(supplied,asset);
        var merged=current.asset();
        merged.setTitleDirect(asset.getTitle());merged.setSummaryDirect(asset.getSummary());
        merged.setAliasesDirect(asset.getAliases());merged.setOriginalTitleDirect(asset.getOriginalTitle());
        merged.setCoverUrlDirect(asset.getCoverUrl());merged.setTaglineDirect(asset.getTagline());
        merged.setPublishYearDirect(asset.getPublishYear());merged.setLockedFields(new LinkedHashSet<>(asset.getLockedFields()));
        if(supplied!=null) {
            if(supplied.getTitle()!=null) merged.setTitleProvisional(false);
            if(!supplied.getPendingTagNames().isEmpty()) merged.setTagsOverride(supplied.getPendingTagNames());
            if(!supplied.getPendingCategoryNames().isEmpty()) merged.setCategoriesOverride(supplied.getPendingCategoryNames());
            merged.getPendingCreators().putAll(supplied.getPendingCreators());
            merged.getPendingExternalIds().addAll(supplied.getPendingExternalIds());
            merged.getPendingCharacters().addAll(supplied.getPendingCharacters());
            merged.getPendingReviews().addAll(supplied.getPendingReviews());
            merged.getPendingRatings().addAll(supplied.getPendingRatings());
        }
        var entity=BookDetail.builder().assetId(owner.getId()).lockedFields(new LinkedHashSet<>()).extraData(new LinkedHashMap<>()).build();
        detailMapper.mergeManualDraftToEntity(current.book(),entity);
        if(detail!=null) detailMapper.mergeManualDraftToEntity(detail,entity);
        var restored=detailMapper.createDraftFromEntity(entity);
        // The legacy adapter truncates precision; preserve the explicit date text.
        if(restored instanceof BookDetailDraft book && entity.getExtraData().get("publishedDateText") instanceof String exact)
            book.setPublishedDateDirect(exact);
        merged.setDataSource(AssetDraft.DataSource.MANUAL);
        save(task,merged,restored);
    }

    /** Ordinary task editor before registration; supplied collections replace, null means omitted. */
    public void edit(PipelineTask task,Asset owner,com.unifiedmedia.cms.dto.AssetUpdateFullRequest request) {
        if(task.getContentVersionId()!=null || !owner.getId().equals(task.getAssetId())) throw new IllegalStateException("任务资料归属已变化");
        if(request.getMediaType()!=null && !request.getMediaType().equals(owner.getMediaType()))
            throw new IllegalArgumentException("当前任务资料不能改变媒体类型");
        var current=read(task,owner,null);
        var draft=current.asset();var book=current.book();
        if(request.getTitle()!=null) {
            if(request.getTitle().isBlank()||request.getTitle().length()>8192) throw new IllegalArgumentException("书名不能为空，且不能超过8192字");
            draft.setTitleDirect(request.getTitle());draft.setTitleProvisional(false);
        }
        if(request.getSummary()!=null) draft.setSummaryDirect(request.getSummary());
        if(request.getAliases()!=null) draft.setAliasesDirect(request.getAliases());
        if(request.getOriginalTitle()!=null) draft.setOriginalTitleDirect(request.getOriginalTitle());
        if(request.getTagline()!=null) draft.setTaglineDirect(request.getTagline());
        if(request.getPublishYear()!=null) draft.setPublishYearDirect(request.getPublishYear());
        if(request.getCoverUrl()!=null && !Objects.equals(request.getCoverUrl(),draft.getCoverUrl()))
            throw new IllegalArgumentException("请通过图片上传或封面选用更新封面");
        if(request.getPublisher()!=null) book.setPublisherDirect(request.getPublisher());
        if(request.getPublishedDate()!=null) book.setPublishedDateDirect(request.getPublishedDate());
        if(request.getLanguage()!=null) book.setLanguageDirect(request.getLanguage());
        if(request.getSubtitle()!=null) book.setSubtitleDirect(request.getSubtitle());
        if(request.getPages()!=null) book.setPagesDirect(request.getPages());
        if(request.getSeriesName()!=null) book.setSeriesNameDirect(request.getSeriesName());
        if(request.getSeriesNumber()!=null) book.setSeriesNumberDirect(request.getSeriesNumber());
        if(request.getTotalBooks()!=null) book.setTotalBooksDirect(request.getTotalBooks());
        if(request.getCompletionStatus()!=null) book.setCompletionStatusDirect(request.getCompletionStatus());
        if(request.getRating()!=null) book.setRatingDirect(request.getRating());
        var extras=new LinkedHashMap<String,Object>(book.getExtraData()==null?Map.of():book.getExtraData());
        if(request.getPublishedDate()!=null) extras.remove("publishedDateText");
        if(request.getTranslator()!=null) extras.put("translator",request.getTranslator());
        if(request.getIsbn()!=null) extras.put("isbn",request.getIsbn());
        book.setExtraData(extras);
        if(request.getTagIds()!=null||request.getTagNames()!=null) {
            Set<String> names=new LinkedHashSet<>();
            if(request.getTagIds()!=null) for(String id:request.getTagIds()) names.add(tags.findById(id(id)).orElseThrow(()->new IllegalArgumentException("标签已不存在")).getName());
            if(request.getTagNames()!=null) names.addAll(request.getTagNames());
            draft.setCurrentTags(new LinkedHashSet<>());draft.setTagsOverride(names);
        }
        if(request.getCategoryIds()!=null||request.getCategoryNames()!=null) {
            Set<String> names=new LinkedHashSet<>();
            if(request.getCategoryIds()!=null) for(String id:request.getCategoryIds()) {
                var category=categories.findById(id(id)).orElseThrow(()->new IllegalArgumentException("分类已不存在"));
                names.add(category.getName()+"|"+category.getMediaType());
            }
            if(request.getCategoryNames()!=null) names.addAll(request.getCategoryNames());
            draft.setCurrentCategories(new LinkedHashSet<>());draft.setCategoriesOverride(names);
        }
        if(request.getCreators()!=null) {
            draft.setCurrentCreators(new EnumMap<>(CreatorRole.class));draft.getPendingCreators().clear();
            for(var creator:request.getCreators()) if(creator.getName()!=null&&!creator.getName().isBlank())
                draft.addCreator(BookVersionRelationsService.role(creator.getRole()),creator.getName());
            if(request.getTranslator()==null) extras.put("translator",draft.getPendingCreators().getOrDefault(CreatorRole.TRANSLATOR,List.of()).stream()
                    .collect(java.util.stream.Collectors.joining("、")));
        }
        if(request.getExternalIds()!=null) {
            draft.getPendingExternalIds().clear();
            for(var identifier:request.getExternalIds()) {
                if(identifier.getSource()==null||identifier.getSource().isBlank()||identifier.getIdentifier()==null||identifier.getIdentifier().isBlank())
                    throw new IllegalArgumentException("来源标识格式无效");
                draft.addExternalId(identifier.getSource(),identifier.getIdentifier(),null);
            }
            if(request.getIsbn()==null) extras.put("isbn",request.getExternalIds().stream()
                    .filter(e->BookVersionMetadataService.isIsbnSource(e.getSource())).map(com.unifiedmedia.cms.dto.AssetUpdateFullRequest.ExternalIdRef::getIdentifier)
                    .collect(java.util.stream.Collectors.joining("、")));
        }
        if(request.getLockedFields()!=null) {
            var locks=BookVersionMetadataService.parseLocks(request.getLockedFields());
            draft.setLockedFields(new LinkedHashSet<>(locks));book.setLockedFields(new LinkedHashSet<>(locks));
        }
        draft.setDataSource(AssetDraft.DataSource.MANUAL);save(task,draft,book);
    }
    private static UUID id(String value) {
        try { return UUID.fromString(value); } catch(RuntimeException invalid) { throw new IllegalArgumentException("标签或分类标识格式无效"); }
    }

    public Drafts read(PipelineTask task,Asset owner,String fileName) {
        if(task.getAssetId()!=null&&!owner.getId().equals(task.getAssetId()))throw new IllegalStateException("任务资料归属已变化");
        AssetDraft draft;BookDetailDraft detail;
        if(task.getWorkingMetadata()==null) {
            draft=new AssetDraft();detail=new BookDetailDraft();
            String name=fileName==null?task.getFilePath():fileName;
            if(name!=null) {
                int slash=Math.max(name.lastIndexOf('/'),name.lastIndexOf('\\'));name=name.substring(slash+1);
                int dot=name.lastIndexOf('.');draft.setTitleDirect(dot>0?name.substring(0,dot):name);draft.setTitleProvisional(true);
            }
        } else {
            var state=task.getWorkingMetadata();
            if(!state.keySet().equals(Set.of("schemaVersion","asset","book")) || !Objects.equals(state.get("schemaVersion"),1))
                throw new IllegalStateException("任务暂存资料格式无效");
            try {
                draft=CODEC.convertValue(state.get("asset"),AssetDraft.class);
                detail=CODEC.convertValue(state.get("book"),BookDetailDraft.class);
                if(draft==null||detail==null) throw new IllegalArgumentException();
            } catch(IllegalArgumentException invalid) { throw new IllegalStateException("任务暂存资料格式无效"); }
        }
        draft.setMediaType(owner.getMediaType());draft.setAutomationLocked(Boolean.TRUE.equals(owner.getAutomationLocked()));
        // Accepted image bytes are authoritative for this input, including after restart.
        images.restore(task,draft);
        return new Drafts(draft,detail);
    }

    private void save(PipelineTask task,AssetDraft asset,MediaDetailDraft book) {
        if(asset==null || !(book instanceof BookDetailDraft)) throw new IllegalStateException("任务暂存资料类型无效");
        try {
            var state=new LinkedHashMap<String,Object>();state.put("schemaVersion",1);
            state.put("asset",safe(CODEC.convertValue(asset,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {})));
            state.put("book",safe(CODEC.convertValue(book,new com.fasterxml.jackson.core.type.TypeReference<Map<String,Object>>() {})));
            task.setWorkingMetadata(sanitizer.sanitize(state));tasks.saveAndFlush(task);
        } catch(IllegalArgumentException invalid) { throw new IllegalStateException("任务暂存资料格式无效"); }
    }

    private static void protectLocks(Drafts current,Drafts incoming) {
        var before=current.asset();var after=incoming.asset();var book=incoming.book();
        var previous=current.book();
        var locks=new LinkedHashSet<>(before.getLockedFields());locks.addAll(previous.getLockedFields());
        if(locks.contains("title")) { after.setTitleDirect(before.getTitle());after.setTitleProvisional(before.isTitleProvisional()); }
        if(locks.contains("summary")) after.setSummaryDirect(before.getSummary());
        if(locks.contains("aliases")) after.setAliasesDirect(before.getAliases());
        if(locks.contains("originalTitle")) after.setOriginalTitleDirect(before.getOriginalTitle());
        if(locks.contains("tagline")) after.setTaglineDirect(before.getTagline());
        if(locks.contains("publishYear")) after.setPublishYearDirect(before.getPublishYear());
        if(locks.contains("coverUrl")) after.setCoverUrlDirect(before.getCoverUrl());
        if(locks.contains("tags")) { after.setCurrentTags(before.getCurrentTags());after.getPendingTagNames().clear();after.getPendingTagNames().addAll(before.getPendingTagNames()); }
        if(locks.contains("categories")) { after.setCurrentCategories(before.getCurrentCategories());after.getPendingCategoryNames().clear();after.getPendingCategoryNames().addAll(before.getPendingCategoryNames()); }
        for(var role:CreatorRole.values()) {
            String field=role==CreatorRole.AUTHOR?"author":role==CreatorRole.TRANSLATOR?"translator":"creators";
            if(locks.contains(field)) {
                after.getCurrentCreators().remove(role);after.getPendingCreators().remove(role);
                if(before.getCurrentCreators().containsKey(role)) after.getCurrentCreators().put(role,before.getCurrentCreators().get(role));
                if(before.getPendingCreators().containsKey(role)) after.getPendingCreators().put(role,before.getPendingCreators().get(role));
            }
        }
        if(locks.contains("externalIds")) { after.getPendingExternalIds().clear();after.getPendingExternalIds().addAll(before.getPendingExternalIds()); }
        if(locks.contains("ratings")) { after.setCurrentRatings(before.getCurrentRatings());after.getPendingRatings().clear();after.getPendingRatings().addAll(before.getPendingRatings()); }
        if(locks.contains("reviews")) { after.setCurrentReviews(before.getCurrentReviews());after.getPendingReviews().clear();after.getPendingReviews().addAll(before.getPendingReviews()); }
        if(locks.contains("characters")) { after.setCurrentCharacters(before.getCurrentCharacters());after.getPendingCharacters().clear();after.getPendingCharacters().addAll(before.getPendingCharacters()); }
        if(locks.contains("subtitle")) book.setSubtitleDirect(previous.getSubtitle());
        if(locks.contains("publisher")) book.setPublisherDirect(previous.getPublisher());
        if(locks.contains("publishedDate")) book.setPublishedDateDirect(previous.getPublishedDate());
        if(locks.contains("language")) book.setLanguageDirect(previous.getLanguage());
        if(locks.contains("pages")) book.setPagesDirect(previous.getPages());
        if(locks.contains("seriesName")) book.setSeriesNameDirect(previous.getSeriesName());
        if(locks.contains("seriesNumber")) book.setSeriesNumberDirect(previous.getSeriesNumber());
        if(locks.contains("totalBooks")) book.setTotalBooksDirect(previous.getTotalBooks());
        if(locks.contains("completionStatus")) book.setCompletionStatusDirect(previous.getCompletionStatus());
        if(locks.contains("rating")) book.setRatingDirect(previous.getRating());
        var extras=new LinkedHashMap<String,Object>(book.getExtraData()==null?Map.of():book.getExtraData());
        for(String field:locks) {
            if(previous.getExtraData()!=null && previous.getExtraData().containsKey(field)) extras.put(field,previous.getExtraData().get(field));
            else extras.remove(field);
        }
        book.setExtraData(extras);
        after.getLockedFields().addAll(locks);book.getLockedFields().addAll(locks);
    }

    private static Object safe(Object raw) {
        if(raw instanceof Map<?,?> map) {
            var out=new LinkedHashMap<String,Object>();
            for(var entry:map.entrySet()) {
                if(!(entry.getKey() instanceof String key)) throw new IllegalArgumentException();
                Object value=entry.getValue();
                if(Set.of("url","avatarUrl","coverUrl").contains(key) && value instanceof String text) {
                    // Runtime remote credentials/queries are not recovery state.
                    // Keep managed resource references; recreate remote candidates in execution.
                    if(text.startsWith("http://")||text.startsWith("https://")) value=null;
                }
                out.put(key,safe(value));
            }
            return out;
        }
        if(raw instanceof List<?> list) return list.stream().map(TaskMetadataStagingService::safe).toList();
        if(raw==null || raw instanceof String || raw instanceof Number || raw instanceof Boolean) return raw;
        throw new IllegalArgumentException();
    }
}
