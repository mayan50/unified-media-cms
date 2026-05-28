package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.Creator;
import com.unifiedmedia.cms.repository.CreatorRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
@RequiredArgsConstructor
public class CreatorService {

    private final CreatorRepository creatorRepository;

    @Transactional(readOnly = true)
    public List<Creator> listAll() {
        return creatorRepository.findAll();
    }

    @Transactional(readOnly = true)
    public List<Creator> search(String query) {
        if (query == null || query.isBlank()) return listAll();
        return creatorRepository.findAll().stream()
                .filter(c -> c.getName().contains(query))
                .toList();
    }
}
