package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.pipeline.spi.VocabularyProvider;
import com.unifiedmedia.cms.repository.CategoryRepository;
import com.unifiedmedia.cms.repository.TagRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.util.List;

/**
 * 受控词表默认实现 — 查询 categories / tags 数据库表。
 * <p>
 * 设计原则：分类控死（严格受控词表），标签放养（允许 LLM 自由推测后合并清洗）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DefaultVocabularyProvider implements VocabularyProvider {

    private final CategoryRepository categoryRepository;
    private final TagRepository tagRepository;

    @Override
    public List<String> getCategoryNames(String mediaType) {
        List<String> names;
        if (mediaType != null && !mediaType.isBlank()) {
            names = categoryRepository.findAll().stream()
                    .filter(c -> mediaType.equalsIgnoreCase(c.getMediaType()))
                    .map(c -> c.getName())
                    .toList();
        } else {
            names = categoryRepository.findAll().stream()
                    .map(c -> c.getName())
                    .toList();
        }
        log.debug("[DefaultVocabularyProvider] getCategoryNames(mediaType={}) → {} items", mediaType, names.size());
        return names;
    }

    @Override
    public List<TagVocabulary> getTagVocabularies(String mediaType) {
        List<TagVocabulary> vocabularies = tagRepository.findAll().stream()
                .map(t -> new TagVocabulary(t.getName(), null))
                .toList();
        log.debug("[DefaultVocabularyProvider] getTagVocabularies() → {} items", vocabularies.size());
        return vocabularies;
    }
}
