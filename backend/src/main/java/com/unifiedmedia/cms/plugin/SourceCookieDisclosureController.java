package com.unifiedmedia.cms.plugin;
import lombok.RequiredArgsConstructor;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/plugins/{plugin}/nodes/{type}/configuration")
public class SourceCookieDisclosureController {
    private final SourceCookieDisclosureService disclosure;
    @PostMapping("/cookie/reveal")
    public ResponseEntity<SourceCookieDisclosureService.RevealedCookie> reveal(@PathVariable String plugin,@PathVariable String type) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header("Pragma","no-cache").header("X-Content-Type-Options","nosniff")
                .body(disclosure.reveal(plugin,type));
    }
}
