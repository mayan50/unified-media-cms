package com.unifiedmedia.cms.ai;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.util.*;

@RestController
@RequestMapping("/api/ai")
@RequiredArgsConstructor
public class AiCatalogController {
    private final AiCatalogService catalog;
    @ExceptionHandler(AiServiceException.class)
    public org.springframework.http.ResponseEntity<Map<String,String>> failure(AiServiceException error){
        return org.springframework.http.ResponseEntity.status(error.getStatusCode()).body(Map.of("code",error.code()));
    }
    @GetMapping public AiCatalogService.Catalog list(){return catalog.catalog();}
    @PostMapping("/services") public AiCatalogService.ServiceView save(@RequestBody AiCatalogService.Draft draft){return catalog.save(draft);}
    @PostMapping("/probe") public AiCatalogService.ProbeResult probe(@RequestBody AiCatalogService.Probe draft){return catalog.probe(draft);}
    @DeleteMapping("/services/{id}") public void delete(@PathVariable UUID id){catalog.delete(id);}
    @GetMapping("/services/{id}/usages") public List<AiCatalogService.ModelUsageView> usages(@PathVariable UUID id){return catalog.usages(id);}
    @PutMapping("/bindings") public AiCatalogService.Catalog bindings(@RequestBody Map<String,UUID> bindings){return catalog.bindings(bindings);}
}
