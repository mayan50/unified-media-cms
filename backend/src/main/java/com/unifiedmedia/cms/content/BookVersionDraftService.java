package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.repository.AssetContentVersionRepository;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.AssetAttachmentRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import java.util.*;

/** Tasks bind an explicit body but read/write its work's common metadata. Never use UI selection as a task locator. */
@Service
@RequiredArgsConstructor
@Transactional(propagation=Propagation.MANDATORY)
public class BookVersionDraftService {
    private final AssetRepository assets;
    private final AssetContentVersionRepository versions;
    private final BookDraftMetadataWriter writer;
    private final BookVersionSourceDataService sourceData;
    private final AssetAttachmentRepository attachments;
    private final BookContentService contents;

    public record Registered(AssetDraft asset, BookDetailDraft detail,
                             com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata metadata) {}

    /** Reload actual registered values, including manual edits, without an execution context. */
    @Transactional
    public Registered readRegistered(UUID assetId, UUID versionId) {
        var owner = assets.lockContentOwner(assetId).orElseThrow(() -> new IllegalStateException("作品不存在"));
        var version = require(owner, versionId);
        return new Registered(assetDraft(owner, version), detailDraft(version), contents.describe(assetId, versionId).metadata());
    }

    /** Persist under the same owner lock as manual editing/deletion. Recheck current locks,
     * not the potentially stale lock snapshot from the start of execution. */
    public Registered commitRegistered(UUID assetId, UUID versionId, AssetDraft draft, MediaDetailDraft detail) {
        Asset owner=assets.lockContentOwner(assetId)
                .orElseThrow(()->new IllegalStateException("作品不存在"));
        var version=require(owner,versionId);
        if(!Boolean.TRUE.equals(owner.getAutomationLocked()))
            writer.merge(version,draft,detail,false);
        sourceData.write(owner,version,draft,false);
        return new Registered(assetDraft(owner,version),detailDraft(version),
                contents.describe(owner.getId(),version.getId()).metadata());
    }

    /** Explicit human adoption bypasses automation locks but does not remove them. */
    public void applyManual(Asset owner,UUID versionId,AssetDraft draft,MediaDetailDraft detail) {
        var version=require(owner,versionId);
        writer.merge(version,draft,detail,true);
        sourceData.write(owner,version,draft,true);
    }

    private AssetContentVersion require(Asset owner,UUID id) {
        if(id==null) throw new IllegalStateException("缺少任务绑定版本");
        return versions.findById(id).filter(v->owner.getId().equals(v.getAssetId()))
                .orElseThrow(()->new IllegalStateException("任务版本不存在或归属已变化"));
    }

    private AssetDraft assetDraft(Asset owner,AssetContentVersion version) {
        var draft=new AssetDraft();
        draft.setTitleDirect(version.getTitleOverride());draft.setTitleProvisional(false);
        draft.setSummaryDirect(version.getSummaryOverride());draft.setTaglineDirect(version.getTagline());
        draft.setAliasesDirect(version.getAliases());draft.setOriginalTitleDirect(version.getOriginalTitle());
        draft.setPublishYearDirect(version.getPublishYear());draft.setMediaType(owner.getMediaType());
        if(version.getCoverAttachmentId()!=null) {
            var cover=attachments.findById(version.getCoverAttachmentId()).filter(a->owner.getId().equals(a.getAsset().getId()))
                    .orElseThrow(()->new IllegalStateException("版本封面归属无效"));
            draft.setCoverUrlDirect(cover.getVfsUri());
        }
        draft.setAutomationLocked(Boolean.TRUE.equals(owner.getAutomationLocked()));
        draft.setLockedFields(new LinkedHashSet<>(version.getLockedFields()));
        draft.setCurrentTags(version.getTags().stream().map(Tag::getName).collect(java.util.stream.Collectors.toSet()));
        draft.setCurrentCategories(version.getCategories().stream().map(Category::getName).collect(java.util.stream.Collectors.toSet()));
        var creators=new EnumMap<CreatorRole,List<String>>(CreatorRole.class);
        creators.put(CreatorRole.AUTHOR,new ArrayList<>(version.getAuthors()));
        if(version.getTranslator()!=null && !version.getTranslator().isBlank())
            creators.put(CreatorRole.TRANSLATOR,new ArrayList<>(List.of(version.getTranslator())));
        for(var c:version.getContributors()) creators.computeIfAbsent(BookVersionRelationsService.role(c.role()),k->new ArrayList<>()).add(c.name());
        draft.setCurrentCreators(creators);
        draft.setCurrentTracks(version.getChapterCatalog().chapters());
        sourceData.restore(version,draft);
        return draft;
    }

    private BookDetailDraft detailDraft(AssetContentVersion version) {
        var draft=new BookDetailDraft();
        draft.setSubtitleDirect(version.getSubtitle());draft.setPublisherDirect(version.getPublisher());
        draft.setPublishedDateDirect(version.getPublishedDate());draft.setLanguageDirect(version.getLanguage());
        draft.setPagesDirect(version.getPages());draft.setSeriesNameDirect(version.getSeriesName());
        draft.setSeriesNumberDirect(version.getSeriesNumber());draft.setTotalBooksDirect(version.getTotalBooks());
        draft.setCompletionStatusDirect(version.getCompletionStatus());draft.setRatingDirect(version.getRating());
        draft.setWordCountDirect((long)version.getNonWhitespaceCharCount());
        draft.setChapterCountDirect(version.getChapterCatalog().chapters().size());
        var extras=new LinkedHashMap<String,Object>(version.getExtraData());
        if(version.getTranslator()!=null) extras.put("translator",version.getTranslator());
        if(version.getIsbn()!=null) extras.put("isbn",version.getIsbn());
        draft.setExtraData(extras);draft.setLockedFields(new LinkedHashSet<>(version.getLockedFields()));
        return draft;
    }

}
