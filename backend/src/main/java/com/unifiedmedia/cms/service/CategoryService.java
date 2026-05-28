package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.CategoryRequest;
import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.CategoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CategoryService {

    private final CategoryRepository categoryRepository;
    private final AssetRepository assetRepository;

    @Transactional(readOnly = true)
    public List<Category> listAll() {
        return categoryRepository.findAll();
    }

    @Transactional
    public Category create(CategoryRequest req) {
        Category c = new Category();
        c.setName(req.getName());
        c.setMediaType(req.getMediaType());
        return categoryRepository.save(c);
    }

    @Transactional
    public Category update(UUID id, CategoryRequest req) {
        Category c = categoryRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Category not found: " + id));
        c.setName(req.getName());
        if (req.getMediaType() != null) c.setMediaType(req.getMediaType());
        return categoryRepository.save(c);
    }

    @Transactional
    public void delete(UUID id) {
        if (assetRepository.existsByCategoryId(id)) {
            throw new IllegalStateException("该分类下仍有资产，无法删除");
        }
        categoryRepository.deleteById(id);
    }
}
