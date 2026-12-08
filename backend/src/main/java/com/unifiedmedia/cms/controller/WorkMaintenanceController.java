package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.content.*;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.ResponseEntity;
import java.util.*;

@RestController @RequestMapping("/api/works/maintenance") @RequiredArgsConstructor
public class WorkMaintenanceController {
    private final WorkMaintenanceQueue queue;
    private final WorkMaintenanceDeletion deletion;
    public record Request(List<UUID> ids,boolean all,boolean repair){}
    public record PreviewRequest(List<UUID> ids,boolean cleanupAll){}
    public record DeleteRequest(List<WorkMaintenanceDeletion.Target> targets,boolean cleanupOnly){}
    @GetMapping public WorkMaintenanceQueue.Page list(@RequestParam(defaultValue="") String search,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="20") int size){return queue.list(search,page,size);}
    @PostMapping("/request") public Map<String,Integer> request(@RequestBody Request request){return Map.of("queued",queue.request(request.ids(),request.all(),request.repair()));}
    @PostMapping("/delete-preview") public List<WorkMaintenanceDeletion.Target> preview(@RequestBody PreviewRequest request){return deletion.preview(request.ids(),request.cleanupAll());}
    @PostMapping("/delete") public List<WorkMaintenanceDeletion.Result> delete(@RequestBody DeleteRequest request){return deletion.delete(request.targets(),request.cleanupOnly());}
    @ExceptionHandler(IllegalArgumentException.class) public ResponseEntity<?> invalid(){return ResponseEntity.badRequest().body(Map.of("message","操作范围不合法，请刷新后重试"));}
}
