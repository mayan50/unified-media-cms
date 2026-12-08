package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.product.OrganizerInputPreviewService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/products/novel-organizer/input-preview")
@RequiredArgsConstructor
public class OrganizerInputPreviewController {
    private final OrganizerInputPreviewService previews;

    @PostMapping
    public OrganizerInputPreviewService.Preview preview(@RequestBody OrganizerInputPreviewService.Request request) {
        return previews.preview(request);
    }
}
