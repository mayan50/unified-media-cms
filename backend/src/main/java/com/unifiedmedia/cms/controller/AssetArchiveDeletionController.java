package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.service.FormalArchiveDeletion;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/assets/{id}/archive-deletion")
@RequiredArgsConstructor
public class AssetArchiveDeletionController {
    private final FormalArchiveDeletion deletion;

    @GetMapping
    public FormalArchiveDeletion.Preview preview(@PathVariable UUID id) {
        return deletion.preview(id);
    }

    @PostMapping
    public FormalArchiveDeletion.Result execute(@PathVariable UUID id, @RequestBody FormalArchiveDeletion.Selection selection) {
        return deletion.execute(id, selection);
    }
}
