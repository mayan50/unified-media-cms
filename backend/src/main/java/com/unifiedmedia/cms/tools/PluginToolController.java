package com.unifiedmedia.cms.tools;

import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import java.util.*;

@RestController
@RequestMapping("/api/tools")
public class PluginToolController {
    private final PluginToolService tools;
    public PluginToolController(PluginToolService tools){this.tools=tools;}
    public record Input(String text) { }
    @GetMapping public List<Map<String,Object>> list(){return tools.tools();}
    @PostMapping("/{id}/preview") public Map<String,Object> preview(@PathVariable String id,@RequestBody Input input){return tools.preview(id,input.text());}
    @PostMapping("/{id}/jobs") public Map<String,Object> start(@PathVariable String id,@RequestBody PluginToolService.Start input){return tools.start(id,input);}
    @GetMapping("/jobs") public List<Map<String,Object>> jobs(){return tools.list();}
    @GetMapping("/jobs/{id}") public Map<String,Object> job(@PathVariable UUID id,@RequestParam(defaultValue="0") int offset,@RequestParam(defaultValue="100") int limit,@RequestParam(defaultValue="false") boolean unsuccessful){return tools.get(id,offset,limit,unsuccessful);}
    @PostMapping("/jobs/{id}/pause") public Map<String,Object> pause(@PathVariable UUID id){return tools.pause(id);}
    public record Resume(Boolean batchAcceleration) { }
    @PostMapping("/jobs/{id}/resume") public Map<String,Object> resume(@PathVariable UUID id,@RequestBody(required=false) Resume input){return tools.resume(id,input==null?null:input.batchAcceleration());}
    @GetMapping(value="/jobs/{id}/remaining",produces="text/plain;charset=UTF-8") public ResponseEntity<String> remaining(@PathVariable UUID id){return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION,"attachment; filename=remaining-links.txt").body(tools.remaining(id));}
}
