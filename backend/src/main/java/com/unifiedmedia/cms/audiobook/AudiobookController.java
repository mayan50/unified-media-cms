package com.unifiedmedia.cms.audiobook;

import com.unifiedmedia.cms.library.service.LibraryMaintenanceExecution;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@RestController
@RequestMapping("/api/audiobooks")
@RequiredArgsConstructor
public class AudiobookController {
    private final AudiobookService audiobooks;
    private final AudiobookMetadataSources sources;
    private final LibraryMaintenanceExecution maintenance;

    @PostMapping("/preview")
    public AudiobookService.Preview preview(@RequestBody AudiobookService.Selection selection) {
        return audiobooks.preview(selection);
    }

    @PostMapping("/import")
    public ResponseEntity<Map<String, Object>> submit(@RequestBody AudiobookService.ImportRequest request) {
        var result = maintenance.submitAudiobook(audiobooks.freeze(request));
        return ResponseEntity.status(result.containsKey("message") ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.ACCEPTED).body(result);
    }

    @GetMapping("/metadata")
    public List<AudiobookMetadataSources.Candidate> search(@RequestParam String title,
            @RequestParam(required = false) String author, @RequestParam(required = false) String region) {
        return sources.search(title, author, region);
    }

    @GetMapping("/{assetId}")
    public AudiobookService.Detail detail(@PathVariable UUID assetId) {
        return audiobooks.detail(assetId);
    }

    @PutMapping("/{assetId}/progress")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void progress(@PathVariable UUID assetId, @RequestBody AudiobookService.Progress progress) {
        audiobooks.saveProgress(assetId, progress);
    }
}
