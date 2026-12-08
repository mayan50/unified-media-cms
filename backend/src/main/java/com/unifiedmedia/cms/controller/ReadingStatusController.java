package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.repository.AssetRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.http.HttpStatus;
import java.util.*;

@RestController @RequestMapping("/api/assets") @RequiredArgsConstructor
public class ReadingStatusController {
    private final AssetRepository assets;
    public record Update(String status,String expectedStatus) {}
    @PutMapping("/{id}/reading-status") @Transactional
    public Map<String,String> update(@PathVariable UUID id,@RequestBody Update update) {
        if(update==null || update.status()==null || update.expectedStatus()==null || !Set.of("none","want","reading","done").contains(update.status()))
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"阅读标记无效");
        var asset=assets.lockContentOwner(id).orElseThrow(()->new ResponseStatusException(HttpStatus.NOT_FOUND,"作品不存在"));
        if(!"BOOK".equals(asset.getMediaType()))throw new ResponseStatusException(HttpStatus.BAD_REQUEST,"此作品不是图书");
        if(!asset.getReadingStatus().equals(update.expectedStatus()))throw new ResponseStatusException(HttpStatus.CONFLICT,"阅读标记已变化，请刷新后重试");
        asset.setReadingStatus(update.status());assets.save(asset);
        return Map.of("status",asset.getReadingStatus());
    }
}
