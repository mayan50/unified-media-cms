package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.dto.AuthorDetailResponse;
import com.unifiedmedia.cms.service.AuthorService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController @RequestMapping("/api/authors") @RequiredArgsConstructor
public class AuthorController {
    private final AuthorService authors;
    private final com.unifiedmedia.cms.content.AuthorProfileStore profiles;
    @GetMapping public AuthorDetailResponse detail(@RequestParam String name,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="30") int size) {return authors.detail(name,page,size);}
    @PostMapping("/refresh") public AuthorService.Refresh refresh(@RequestParam String name,@RequestParam(defaultValue="0") int page,@RequestParam(defaultValue="30") int size){return authors.refresh(name,page,size);}
    @GetMapping("/avatars/{id}") public org.springframework.http.ResponseEntity<byte[]> avatar(@PathVariable java.util.UUID id){
        return profiles.image(id).map(image->org.springframework.http.ResponseEntity.ok()
                .cacheControl(org.springframework.http.CacheControl.maxAge(java.time.Duration.ofDays(1)))
                .eTag(image.hash()).contentType(org.springframework.http.MediaType.parseMediaType(image.type())).body(image.bytes()))
                .orElseGet(()->org.springframework.http.ResponseEntity.notFound().build());
    }
}
