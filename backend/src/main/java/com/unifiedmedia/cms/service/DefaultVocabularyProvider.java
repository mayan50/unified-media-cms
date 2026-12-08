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
 * 分类与标签优先复用库内名称，允许有依据的新词。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class DefaultVocabularyProvider implements VocabularyProvider {

    private final CategoryRepository categoryRepository;
    private final TagRepository tagRepository;

    @Override
    public com.unifiedmedia.cms.pipeline.core.BookMetadataVocabulary snapshot(String mediaType) {
        return new com.unifiedmedia.cms.pipeline.core.BookMetadataVocabulary(
                categoryRepository.findAll().stream().filter(c->mediaType.equalsIgnoreCase(c.getMediaType())).map(c->c.getName()).sorted().toList(),
                tagRepository.findAll().stream().map(t->t.getName()).sorted().toList());
    }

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
        if ("BOOK".equalsIgnoreCase(mediaType)) {
            var choices=new java.util.LinkedHashSet<>(names);
            choices.addAll(com.unifiedmedia.cms.pipeline.core.BookTaxonomy.suggestions("categories"));
            return List.copyOf(choices);
        }
        return names;
    }

    @Override
    public List<TagVocabulary> getTagVocabularies(String mediaType) {
        List<TagVocabulary> vocabularies = tagRepository.findAll().stream()
                .map(t -> new TagVocabulary(t.getName(), null))
                .toList();
        log.debug("[DefaultVocabularyProvider] getTagVocabularies() → {} items", vocabularies.size());
        if ("BOOK".equalsIgnoreCase(mediaType)) {
            var names=new java.util.LinkedHashSet<String>();
            vocabularies.forEach(v->names.add(v.name()));
            names.addAll(com.unifiedmedia.cms.pipeline.core.BookTaxonomy.suggestions("tags"));
            return names.stream().map(name->new TagVocabulary(name,null)).toList();
        }
        return vocabularies;
    }
}
