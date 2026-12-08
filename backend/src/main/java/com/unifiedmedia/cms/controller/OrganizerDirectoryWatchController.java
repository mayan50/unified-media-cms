package com.unifiedmedia.cms.controller;
import com.unifiedmedia.cms.product.OrganizerDirectoryWatchService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.*;
@RestController @RequestMapping("/api/organizer-directory-watches") @RequiredArgsConstructor
public class OrganizerDirectoryWatchController {
    private final OrganizerDirectoryWatchService service;
    private final com.unifiedmedia.cms.product.OrganizerManualExecutionService manual;
    public record ScheduleDraft(String expression,String timeZone) {}
    @PostMapping("/schedule-preview") public com.unifiedmedia.cms.product.OrganizerCronSchedule.Preview preview(@RequestBody ScheduleDraft draft){return com.unifiedmedia.cms.product.OrganizerCronSchedule.preview(draft.expression(),draft.timeZone(),java.time.Instant.now());}
    @GetMapping public List<OrganizerDirectoryWatchService.Watch> list(){return service.list();}
    @GetMapping("/capabilities") public OrganizerDirectoryWatchService.Capability capabilities(@RequestParam UUID storageNodeId){return service.capabilities(storageNodeId);}
    @GetMapping("/{id}/history") public List<OrganizerDirectoryWatchService.History> history(@PathVariable UUID id){return service.history(id);}
    @PostMapping("/{id}/check") public void check(@PathVariable UUID id){service.checkNow(id);}
    @PostMapping("/{id}/execute") public Map<String,Integer> execute(@PathVariable UUID id){return Map.of("count",manual.request(id));}
    @PostMapping public Map<String,UUID> save(@RequestBody OrganizerDirectoryWatchService.Update update){return Map.of("id",service.save(update));}
    @DeleteMapping("/{id}") public void remove(@PathVariable UUID id){service.remove(id);}
}
