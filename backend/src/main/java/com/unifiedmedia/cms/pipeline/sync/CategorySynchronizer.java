package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.repository.CategoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

@Component
@RequiredArgsConstructor
public class CategorySynchronizer implements AssetDataSynchronizer {

    private final CategoryRepository categoryRepository;

    @Override
    public void synchronize(AssetDraft draft, Asset managedAsset) {
        Set<String> pendingCats = draft.getPendingCategoryNames();
        if (pendingCats.isEmpty()) return;

        // 批量查询已有 category（唯一约束是 name + media_type，但 findByNameIn 只按 name）
        List<Category> existing = categoryRepository.findByNameIn(pendingCats);
        Map<String, Category> existMap = existing.stream().collect(Collectors.toMap(Category::getName, c -> c));

        for (String name : pendingCats) {
            Category cat = existMap.get(name);
            if (cat == null) {
                // 新 category：不 save，让 assetRepository.save() 的 CascadeType.PERSIST 级联创建
                cat = Category.builder().name(name).mediaType(managedAsset.getMediaType()).build();
                existMap.put(name, cat);
            }
            // 避免重复添加
            boolean alreadyInSet = managedAsset.getCategories().stream()
                    .anyMatch(c -> c.getName().equals(name));
            if (!alreadyInSet) {
                managedAsset.getCategories().add(cat);
            }
        }

        draft.getPendingCategoryNames().clear();
    }
}
