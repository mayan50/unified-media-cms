package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.service.StorageLoginService;
import org.springframework.web.bind.annotation.*;
import org.springframework.http.*;
import java.util.UUID;

@RestController
@RequestMapping("/api/storage-login")
public class StorageLoginController {
    private final StorageLoginService logins;
    public StorageLoginController(StorageLoginService logins){this.logins=logins;}
    public record Start(String providerType,String method,String input,UUID nodeId){@Override public String toString(){return "StorageLoginStart{***}";}}
    @PostMapping public ResponseEntity<StorageLoginService.View> start(@RequestBody Start request){
        if(request.input()!=null&&request.input().length()>16384)throw new IllegalArgumentException("登录信息过长");
        var input=request.input()==null?new char[0]:request.input().toCharArray();
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(logins.start(request.providerType(),request.method(),input,request.nodeId()));
    }
    @PostMapping("/{id}/poll") public ResponseEntity<StorageLoginService.View> poll(@PathVariable UUID id){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(logins.poll(id));}
    @GetMapping(value="/{id}/qr",produces=MediaType.IMAGE_PNG_VALUE) public ResponseEntity<byte[]> image(@PathVariable UUID id){return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header("X-Content-Type-Options","nosniff").body(logins.image(id));}
    @DeleteMapping("/{id}") public ResponseEntity<Void> cancel(@PathVariable UUID id){logins.cancel(id);return ResponseEntity.noContent().build();}
}
