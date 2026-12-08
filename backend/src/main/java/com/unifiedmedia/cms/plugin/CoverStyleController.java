package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.content.cover.*;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import java.util.UUID;

/** Settings and side-effect-free preview; generating a library resource is a separate operation. */
@RestController
@RequestMapping("/api/plugins/{pluginId}")
@RequiredArgsConstructor
public class CoverStyleController {
    private final CoverStyleSettingsService settings;
    private final ManagedCoverRendering renderer;
    private final BookCoverRenderer generators;
    private final NodeDefaultSettingsService defaults;

    @GetMapping("/configuration") public CoverStyleSettingsService.Configuration configuration(@PathVariable String pluginId) {
        var provider=requirePlugin(pluginId);return new CoverStyleSettingsService.Configuration(common(provider),settings.configurationFor(provider.nodeType()).epubOverride());
    }
    private CoverStyleSettings common(BookCoverRenderer.Producer provider){return CoverStyleSettings.fromParameters(defaults.view(provider.pluginId(),provider.nodeType()).values());}
    @PutMapping("/configuration") public CoverStyleSettingsService.Configuration configure(
            @PathVariable String pluginId,@RequestBody CoverStyleSettingsService.Configuration value) {
        var provider=requirePlugin(pluginId);
        validate(provider,value.common());if(value.epubOverride()!=null)validate(provider,value.epubOverride());
        return settings.saveConfigurationFor(provider.nodeType(),value);
    }
    private BookCoverRenderer.Producer requirePlugin(String id){
        if(id.equals("builtin-book-cover")||id.equals("format-converter"))id=BookCoverRenderer.LEGACY_PLUGIN;
        var provider=generators.producer(id,null,null);
        if(!"cover-style".equals(provider.implementation().configurationEditor()))throw new IllegalArgumentException("该插件使用普通参数配置");
        return provider;
    }
    private void validate(BookCoverRenderer.Producer provider,CoverStyleSettings value){
        var parameters=BookCoverRenderer.legacyParameters(value);defaults.validateProductOverrides(provider.nodeType(),parameters);provider.implementation().validateConfiguration(parameters);
    }

    public record Preview(String title, String author, UUID versionId, CoverStyleSettings options) {
        @Override public String toString() { return "CoverPreview{text=***}"; }
    }

    @PostMapping(value="/cover-thumbnail",produces=MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> thumbnail(@PathVariable String pluginId,@RequestBody Preview request) throws java.io.IOException {
        byte[] full=preview(pluginId,request).getBody();
        var source=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(full));
        var target=new java.awt.image.BufferedImage(150,210,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var graphics=target.createGraphics();
        try {graphics.setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION,java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC);graphics.drawImage(source,0,0,150,210,null);}
        finally {graphics.dispose();}
        var output=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(target,"png",output);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_PNG).body(output.toByteArray());
    }

    @PostMapping(value = "/cover-preview", produces = MediaType.IMAGE_PNG_VALUE)
    public ResponseEntity<byte[]> preview(@PathVariable String pluginId,@RequestBody Preview request) {
        var provider=requirePlugin(pluginId);
        var value=request.options()==null?common(provider):request.options();
        validate(provider,value);
        var recipe=new com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe(provider.pluginId(),provider.version(),provider.nodeType(),BookCoverRenderer.legacyParameters(value));
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).contentType(MediaType.IMAGE_PNG)
                .body(renderer.render(request.title(), request.author(), request.versionId(),value.withRecipe(recipe)));
    }
}
