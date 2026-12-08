package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.Language;
import com.unifiedmedia.cms.repository.LanguageRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class LanguageService {

    private final LanguageRepository languageRepository;

    @Transactional(readOnly = true)
    public List<Language> listAll() {
        return languageRepository.findAllByOrderBySortOrderAscCodeAsc();
    }
}
