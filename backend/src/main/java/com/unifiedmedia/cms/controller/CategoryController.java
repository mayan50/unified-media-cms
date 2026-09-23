package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.entity.Category;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.CategoryRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/categories")
@RequiredArgsConstructor
public class CategoryController {

    private final CategoryRepository categoryRepository;
    private final AssetRepository assetRepository;

    @GetMapping
    public ResponseEntity<List<Category>> list() {
        return ResponseEntity.ok(categoryRepository.findAll());
    }

    @PostMapping
    public Category create(@RequestBody Map<String, String> body) {
        String name = body.get("name");
        String mediaType = body.get("mediaType");
        if (name == null || name.isBlank()) throw new IllegalArgumentException("分类名不能为空");
        return categoryRepository.save(Category.builder().name(name.trim()).mediaType(mediaType).build());
    }

    @PutMapping("/{id}")
    public Category update(@PathVariable UUID id, @RequestBody Map<String, String> body) {
        Category c = categoryRepository.findById(id).orElseThrow(() -> new IllegalArgumentException("Category not found: " + id));
        if (body.containsKey("name")) c.setName(body.get("name").trim());
        if (body.containsKey("mediaType")) c.setMediaType(body.get("mediaType"));
        return categoryRepository.save(c);
    }

    @DeleteMapping("/{id}")
    public ResponseEntity<Void> delete(@PathVariable UUID id) {
        if (assetRepository.existsByCategoryId(id)) {
            throw new IllegalStateException("该分类仍被资产引用，无法删除");
        }
        categoryRepository.deleteById(id);
        return ResponseEntity.noContent().build();
    }
}
