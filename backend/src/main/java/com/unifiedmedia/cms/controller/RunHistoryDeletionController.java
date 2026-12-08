package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.pipeline.run.RunHistoryDeletionService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import java.util.UUID;

@RestController
@RequestMapping("/api/processing-records")
@RequiredArgsConstructor
public class RunHistoryDeletionController {
    private final RunHistoryDeletionService deletion;
    @DeleteMapping("/{runId}")
    public ResponseEntity<Void> delete(@PathVariable UUID runId) {
        deletion.delete(runId);
        return ResponseEntity.noContent().build();
    }
}
