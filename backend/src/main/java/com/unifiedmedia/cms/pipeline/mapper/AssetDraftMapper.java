package com.unifiedmedia.cms.pipeline.mapper;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.enums.CharacterType;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.core.CreatorRole;
import com.unifiedmedia.cms.pipeline.payload.ChapterInfo;
import com.unifiedmedia.cms.repository.*;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class AssetDraftMapper {

    private final CreatorRepository creatorRepository;
    private final AssetCreatorRepository assetCreatorRepository;
    private final MediaTrackRepository mediaTrackRepository;
    private final MediaReviewRepository mediaReviewRepository;
    private final MediaRatingRepository mediaRatingRepository;
    private final AssetCharacterRepository assetCharacterRepository;

    /** Explicit human command only. Existing locks still protect later automation, not this edit. */
    public void mergeManualDraftToEntity(AssetDraft draft, Asset managedAsset) {
        if (draft.getTitle()!=null) { managedAsset.setTitle(draft.getTitle()); managedAsset.setTitleProvisional(false); }
        if (draft.getSummary()!=null) managedAsset.setSummary(draft.getSummary());
        if (draft.getOriginalTitle()!=null) managedAsset.setOriginalTitle(draft.getOriginalTitle());
        if (draft.getCoverUrl()!=null) managedAsset.setCoverUrl(draft.getCoverUrl());
        if (draft.getTagline()!=null) managedAsset.setTagline(draft.getTagline());
        if (draft.getPublishYear()!=null) managedAsset.setPublishYear(draft.getPublishYear());
        if (draft.getMediaType()!=null) managedAsset.setMediaType(draft.getMediaType());
        if (draft.getLockedFields()!=null) managedAsset.getLockedFields().addAll(draft.getLockedFields());
    }

    public void mergeDraftToEntity(AssetDraft draft, Asset managedAsset) {
        if (draft.getTitle() != null) {
            managedAsset.updateTitle(draft.getTitle());
            if (java.util.Objects.equals(managedAsset.getTitle(),draft.getTitle()))
                managedAsset.setTitleProvisional(draft.isTitleProvisional());
        }
        if (draft.getSummary() != null) managedAsset.updateSummary(draft.getSummary());
        if(draft.getOriginalTitle()!=null && !managedAsset.getLockedFields().contains("originalTitle")) managedAsset.setOriginalTitle(draft.getOriginalTitle());
        if (draft.getCoverUrl() != null) managedAsset.updateCoverUrl(draft.getCoverUrl());
        if (draft.getTagline() != null) managedAsset.updateTagline(draft.getTagline());
        if (draft.getPublishYear() != null) managedAsset.updatePublishYear(draft.getPublishYear());
        if (draft.getMediaType() != null) managedAsset.setMediaType(draft.getMediaType());
        // ★ PLUGIN-03B.1 六：字段锁持久化 —— 人工锁（draft.lockedFields）必须落库，
        //   resume/retry 后 createDraftFromEntity 才能恢复锁并继续阻止自动覆盖。
        if (draft.getLockedFields() != null) {
            managedAsset.getLockedFields().addAll(draft.getLockedFields());
        }
    }

    public AssetDraft createDraftFromEntity(Asset entity) {
        AssetDraft draft = new AssetDraft();
        draft.setTitleDirect(entity.getTitle());
        draft.setTitleProvisional(entity.isTitleProvisional());
        draft.setSummaryDirect(entity.getSummary());
        draft.setAliasesDirect(entity.getAliases());draft.setOriginalTitleDirect(entity.getOriginalTitle());
        draft.setCoverUrlDirect(entity.getCoverUrl());
        draft.setTaglineDirect(entity.getTagline());
        draft.setPublishYearDirect(entity.getPublishYear());
        draft.setMediaType(entity.getMediaType());
        draft.setLockedFields(entity.getLockedFields() != null ? entity.getLockedFields() : new HashSet<>());
        // ★ PLUGIN-03C 四.2：全局自动化锁镜像恢复（resume/retry 后继续阻止自动写入）
        draft.setAutomationLocked(Boolean.TRUE.equals(entity.getAutomationLocked()));

        // Tags
        if (entity.getTags() != null) {
            draft.setCurrentTags(entity.getTags().stream().map(Tag::getName).collect(Collectors.toSet()));
        }
        // Categories
        if (entity.getCategories() != null) {
            draft.setCurrentCategories(entity.getCategories().stream().map(Category::getName).collect(Collectors.toSet()));
        }
        // Creators
        List<AssetCreator> acs = assetCreatorRepository.findByAssetId(entity.getId());
        if (!acs.isEmpty()) {
            Map<CreatorRole, List<String>> creators = new EnumMap<>(CreatorRole.class);
            for (AssetCreator ac : acs) {
                creatorRepository.findById(ac.getCreatorId()).ifPresent(c ->
                        creators.computeIfAbsent(ac.getRole(), k -> new ArrayList<>()).add(c.getName()));
            }
            draft.setCurrentCreators(creators);
        }
        // Tracks — 恢复 lineNumber 用于 EPUB 章节切分
        List<MediaTrack> tracks = mediaTrackRepository.findByAssetIdOrderByTrackIndexAsc(entity.getId());
        if (!tracks.isEmpty()) {
            draft.setCurrentTracks(tracks.stream()
                    .map(t -> new ChapterInfo(t.getTitle(), t.getLineNumber() != null ? t.getLineNumber() : 0, 0, ""))
                    .collect(Collectors.toList()));
        }
        // Reviews
        List<MediaReview> reviews = mediaReviewRepository.findByAssetIdOrderByCreatedAtDesc(entity.getId());
        if (!reviews.isEmpty()) {
            draft.setCurrentReviews(reviews.stream().map(r -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("author", r.getAuthor()); m.put("content", r.getContent());
                m.put("rating", r.getRating()); m.put("source", r.getSourcePlatform());
                return m;
            }).collect(Collectors.toList()));
        }
        // Ratings
        List<MediaRating> ratings = mediaRatingRepository.findByAssetId(entity.getId());
        if (!ratings.isEmpty()) {
            draft.setCurrentRatings(ratings.stream().map(r -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("source", r.getSourcePlatform()); m.put("value", r.getRatingValue());
                m.put("max", r.getMaxValue()); m.put("count", r.getRatingCount());
                return m;
            }).collect(Collectors.toList()));
        }

        // Characters
        List<AssetCharacter> characters = assetCharacterRepository.findByAssetIdOrderBySortOrder(entity.getId());
        if (!characters.isEmpty()) {
            List<Map<String, Object>> currentChars = characters.stream().map(c -> {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("name", c.getCharacterName());
                m.put("type", c.getCharacterType().name());
                m.put("avatarUrl", c.getAvatarUrl());
                m.put("description", c.getDescription());
                m.put("source", c.getSource());
                return m;
            }).collect(Collectors.toList());
            draft.setCurrentCharacters(currentChars);
        }

        return draft;
    }
}
