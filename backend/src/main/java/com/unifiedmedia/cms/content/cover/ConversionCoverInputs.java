package com.unifiedmedia.cms.content.cover;

import com.unifiedmedia.cms.content.BookConversionCoverService;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.*;

/** One cover input for fingerprint checks and actual execution. Explicit edition covers win. */
@Service @RequiredArgsConstructor
public class ConversionCoverInputs {
    public static final String LAYOUT = "conversionCoverLayout";
    public static final String PALETTE = "conversionCoverPalette";
    public static final String BACKGROUND = "conversionCoverBackgroundId";
    private final BookConversionCoverService covers;
    private final CoverStyleSettingsService settings;
    private final ManagedCoverRendering renderer;
    @org.springframework.beans.factory.annotation.Autowired
    private OrganizerImageSelection imageSelection;
    @org.springframework.beans.factory.annotation.Autowired
    private BookCoverRenderer generators;
    public static final String RECIPE="conversionImageRecipe";
    public static final String ENABLED="conversionGenerateCover";

    public Map<String, Object> snapshot() {
        return snapshot(null);
    }

    public Map<String, Object> snapshot(CoverStyleSettings override) {
        var value = override == null ? imageSelection.selected() : override;
        if(value==null)return Map.of(ENABLED,false);
        // New conversions use the selected plugin's common defaults (or an explicit one-off override).
        // Historical plans still restore their original recipe through fromSnapshot.
        value=generators.freeze(value);
        settings.validateResource(value);
        var snapshot=new LinkedHashMap<String,Object>();
        snapshot.put(ENABLED,true);
        snapshot.put(LAYOUT,value.layout().name());snapshot.put(PALETTE,value.palette().name());
        if(value.backgroundId()!=null) snapshot.put(BACKGROUND,value.backgroundId().toString());
        snapshot.put(RECIPE,new com.fasterxml.jackson.databind.ObjectMapper().valueToTree(value.recipe()).toString());
        return Map.copyOf(snapshot);
    }

    public CoverStyleSettings fromSnapshot(Map<String,Object> fields) {
        if(Boolean.FALSE.equals(fields.get(ENABLED)))return null;
        String layout = (String)fields.get(LAYOUT);
        String palette = (String)fields.get(PALETTE);
        String background = (String)fields.get(BACKGROUND);
        // Previously created plans did not request generated covers; don't change their semantics.
        if (layout == null && palette == null && background == null) return null;
        String recipe=(String)fields.get(RECIPE);
        if(recipe==null||recipe.isBlank())throw new IllegalStateException("此历史转换计划未记录图片插件，请重新发起转换");
        try {
            var value=new CoverStyleSettings(CoverStyleSettings.Layout.valueOf(layout), CoverStyleSettings.Palette.valueOf(palette),CoverStyleSettings.background(background));
            return value.withRecipe(new com.fasterxml.jackson.databind.ObjectMapper().readValue(recipe,com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe.class));
        }
        catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("转换生成器快照不合法");}
        catch (RuntimeException invalid) { throw new IllegalStateException("转换封面配置快照不合法"); }
    }

    public record Input(BookConversionCoverService.Cover explicit, byte[] generated, String hash) {
        public Input { generated = generated == null ? null : generated.clone(); }
        @Override public byte[] generated() { return generated == null ? null : generated.clone(); }
        @Override public String toString() { return "ConversionCoverInput{resource=***}"; }
    }

    public String currentIdentity(UUID asset, UUID version, ResolvedMetadata metadata) {
        var snapshot=snapshot();
        if(Boolean.FALSE.equals(snapshot.get(ENABLED)))return resolve(asset,version,metadata,null).hash();
        try {
            var recipe=new com.fasterxml.jackson.databind.ObjectMapper().readValue(snapshot.get(RECIPE).toString(),com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe.class);
            return resolve(asset,version,metadata,new CoverStyleSettings(CoverStyleSettings.Layout.valueOf(snapshot.get(LAYOUT).toString()),CoverStyleSettings.Palette.valueOf(snapshot.get(PALETTE).toString()),CoverStyleSettings.background(Objects.toString(snapshot.get(BACKGROUND),"")),recipe)).hash();
        }catch(com.fasterxml.jackson.core.JsonProcessingException invalid){throw new IllegalStateException("转换生成器快照不合法");}
    }

    public String currentIdentity(UUID asset, UUID version, ResolvedMetadata metadata, CoverStyleSettings override) {
        return override == null ? currentIdentity(asset, version, metadata) : resolve(asset, version, metadata, override).hash();
    }

    public Input resolve(UUID asset, UUID version, ResolvedMetadata metadata, CoverStyleSettings options) {
        var explicit = covers.describe(asset, version);
        if (explicit != null && (!explicit.generated() || options == null)) return new Input(explicit, null, explicit.hash());
        if (options == null) return new Input(null, null, null);
        byte[] bytes = renderer.render(metadata.title(), metadata.author(), version, options);
        try { return new Input(null, bytes, HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes))); }
        catch (java.security.NoSuchAlgorithmException impossible) { throw new IllegalStateException("封面校验不可用"); }
    }

    public VfsFile copy(Input input, java.util.function.Function<String,java.nio.file.Path> workspace) {
        if (input.explicit() != null) return covers.copy(input.explicit(), workspace);
        byte[] bytes = input.generated();
        if (bytes == null) return null;
        var target = workspace.apply("generated-conversion-cover.png");
        try {
            if(Files.isSymbolicLink(target)||!Files.isRegularFile(target,java.nio.file.LinkOption.NOFOLLOW_LINKS)||Files.size(target)!=0)
                throw new IllegalStateException("封面暂存必须使用空白受管文件");
            Files.write(target, bytes);
        }
        catch (java.io.IOException failure) { throw new IllegalStateException("转换封面暂存失败"); }
        return VfsFile.builder().localPath(target.toString()).fileName("cover.png").format(MediaFormat.PNG)
                .mimeType("image/png").contentHash(input.hash()).size((long) bytes.length).build();
    }
}
