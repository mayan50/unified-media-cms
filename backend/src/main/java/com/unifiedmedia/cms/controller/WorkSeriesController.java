package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.service.WorkSeriesService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/assets/{assetId}/series")
public class WorkSeriesController {
    private final WorkSeriesService series;
    @GetMapping public WorkSeriesService.Page browse(@PathVariable UUID assetId,
            @RequestParam(required=false)UUID library,@RequestParam(defaultValue="0")int page,
            @RequestParam(defaultValue="20")int size) {
        return series.browse(assetId,library,page,size);
    }
}
