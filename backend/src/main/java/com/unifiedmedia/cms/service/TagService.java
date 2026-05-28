package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.dto.TagRequest;
import com.unifiedmedia.cms.entity.Tag;
import com.unifiedmedia.cms.repository.AssetRepository;
import com.unifiedmedia.cms.repository.TagRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class TagService {

    private final TagRepository tagRepository;
    private final AssetRepository assetRepository;

    @Transactional(readOnly = true)
    public List<Tag> listAll() {
        return tagRepository.findAll();
    }

    @Transactional
    public Tag create(TagRequest req) {
        Tag t = new Tag();
        t.setName(req.getName());
        return tagRepository.save(t);
    }

    @Transactional
    public Tag update(UUID id, TagRequest req) {
        Tag t = tagRepository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Tag not found: " + id));
        t.setName(req.getName());
        return tagRepository.save(t);
    }

    @Transactional
    public void delete(UUID id) {
        if (assetRepository.existsByTagId(id)) {
            throw new IllegalStateException("该标签下仍有资产，无法删除");
        }
        tagRepository.deleteById(id);
    }
}
