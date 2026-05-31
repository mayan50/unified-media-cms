package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.Tag;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.repository.TagRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class TagSynchronizer implements AssetDataSynchronizer {

    private final TagRepository tagRepository;

    @Override
    public void synchronize(AssetDraft draft, Asset managedAsset) {
        Set<String> pendingTags = draft.getPendingTagNames();
        if (pendingTags.isEmpty()) return;

        // 批量查询已有 tag
        List<Tag> existing = tagRepository.findByNameIn(pendingTags);
        Map<String, Tag> existMap = existing.stream().collect(Collectors.toMap(Tag::getName, t -> t));

        for (String name : pendingTags) {
            Tag tag = existMap.get(name);
            if (tag == null) {
                // 新 tag：不 save，让 assetRepository.save() 的 CascadeType.PERSIST 级联创建
                tag = Tag.builder().name(name).build();
                existMap.put(name, tag);
            }
            // 避免重复添加（Set 会自动去重，但 equals/hashCode 基于 id，新 tag 没有 id）
            boolean alreadyInSet = managedAsset.getTags().stream()
                    .anyMatch(t -> t.getName().equals(name));
            if (!alreadyInSet) {
                managedAsset.getTags().add(tag);
            }
        }

        draft.getPendingTagNames().clear();
    }
}
