package com.unifiedmedia.cms.plugin;
import org.springframework.web.bind.annotation.*;
import com.unifiedmedia.cms.pipeline.spi.WebSearchProvider;
import java.util.List;
@RestController @RequestMapping("/api/web-search/providers")
public class WebSearchController {
    private final WebSearchSettingsService service;
    public WebSearchController(WebSearchSettingsService service){this.service=service;}
    @ExceptionHandler(WebSearchFailure.class)
    public org.springframework.http.ResponseEntity<java.util.Map<String,String>> failure(WebSearchFailure e){
        return org.springframework.http.ResponseEntity.status(e.getStatusCode()).body(java.util.Map.of("code",e.code(),"message","互联网搜索未完成"));
    }
    @GetMapping("/{id}/settings") public WebSearchSettingsService.View view(@PathVariable String id){return service.view(id);}
    @PutMapping("/{id}/settings") public WebSearchSettingsService.View save(@PathVariable String id,@RequestBody WebSearchSettingsService.Update request){return service.save(id,request);}
    @PostMapping("/{id}/search") public List<WebSearchProvider.Result> search(@PathVariable String id,@RequestBody WebSearchSettingsService.Request request){return service.search(id,request);}
    @PostMapping("/{id}/check") public WebSearchSettingsService.Check check(@PathVariable String id,@RequestBody(required=false) WebSearchSettingsService.CheckRequest request){return service.check(id,request);}
}
