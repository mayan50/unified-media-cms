package com.unifiedmedia.cms.content.cover;

import com.unifiedmedia.cms.pipeline.spi.*;
import com.unifiedmedia.cms.plugin.Pf4jPluginManager;
import com.unifiedmedia.cms.organizer.spi.BookImagePlugin;
import com.unifiedmedia.cms.organizer.spi.BookImageRendering;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

/** Host resource validation and direct image-plugin invocation; no executable graph. */
@Service @RequiredArgsConstructor
public class BookCoverRenderer {
    public static final int WIDTH=1200, HEIGHT=1680;
    /** Historical covers/configuration predate producer identities. Only migrate that known origin. */
    public static final String LEGACY_PLUGIN="text-cover";
    private final Pf4jPluginManager plugins;
    public record Producer(BookImagePlugin implementation,String pluginId,String version,String nodeType){}
    public Producer producer(String id,String nodeType,String expectedVersion){
        var candidates=plugins.captureBookImages().entrySet().stream().filter(e->id.equals(e.getValue().pluginId())
            &&(nodeType==null||e.getKey().equals(nodeType))).toList();
        if(candidates.size()!=1)throw new IllegalStateException("封面生成能力缺失或不明确，请重新选择插件");
        var entry=candidates.get(0);
        if(expectedVersion!=null&&!expectedVersion.equals(entry.getValue().version()))
            throw new IllegalStateException("封面生成插件版本已变化，未替换原生成计划");
        return new Producer(entry.getValue().plugin(),id,entry.getValue().version(),entry.getKey());
    }
    public GeneratedImageRecipe recipe(String recipeId,UUID seed,Map<String,Object> parameters){
        var provider=plugins.captureBookImages().get(recipeId);
        if(provider==null)throw new IllegalStateException("图片插件已被替换，请重新发起处理");
        provider.plugin().validateConfiguration(parameters);
        return new GeneratedImageRecipe(provider.pluginId(),provider.version(),recipeId,provider.plugin().effectiveParameters(seed,parameters));
    }
    public CoverStyleSettings freeze(CoverStyleSettings options){
        var old=options.recipe();
        var provider=producer(old==null?LEGACY_PLUGIN:old.pluginId(),old==null?null:old.nodeType(),old==null?null:old.pluginVersion());
        Map<String,Object> parameters=old==null?legacyParameters(options):old.parameters();
        if(!Objects.equals(CoverStyleSettings.background(Objects.toString(parameters.get("coverBackgroundId"),"")),options.backgroundId()))
            throw new IllegalArgumentException("图片插件背景参数与资源身份不一致");
        provider.implementation().validateConfiguration(parameters);
        return options.withRecipe(new GeneratedImageRecipe(provider.pluginId(),provider.version(),provider.nodeType(),parameters));
    }
    public CoverStyleSettings effectiveOptions(UUID seed,CoverStyleSettings options){
        var frozen=freeze(options);var recipe=frozen.recipe();var provider=producer(recipe.pluginId(),recipe.nodeType(),recipe.pluginVersion());
        var actual=provider.implementation().effectiveParameters(seed,recipe.parameters());
        var layout=options.layout();var palette=options.palette();
        // Keep historical columns readable; the recipe is authoritative for all new producers.
        try{layout=CoverStyleSettings.Layout.valueOf(Objects.toString(actual.get("coverLayout")));}catch(IllegalArgumentException ignored){}
        try{palette=CoverStyleSettings.Palette.valueOf(Objects.toString(actual.get("coverPalette")));}catch(IllegalArgumentException ignored){}
        var result=new CoverStyleSettings(layout,palette,options.backgroundId(),new GeneratedImageRecipe(recipe.pluginId(),recipe.pluginVersion(),recipe.nodeType(),actual));
        var style=result.forEditing();
        return new CoverStyleSettings(layout,palette,options.backgroundId(),result.recipe(),style.composition(),style.decoration(),style.titleFont(),style.authorFont());
    }
    public byte[] render(String title,String author,UUID seed,CoverStyleSettings options){return render(title,author,seed,options,null);}
    public byte[] render(String title,String author,UUID seed,CoverStyleSettings options,CoverBackgroundCodec.Prepared background){
        var frozen=freeze(options);var recipe=frozen.recipe();
        if(options.backgroundId()!=null&&background==null)throw new IllegalStateException("指定封面背景未加载，未回退到纯色封面");
        if(background!=null){var checked=CoverBackgroundCodec.readNormalized(background.png(),background.hash());checked.flush();}
        var provider=producer(recipe.pluginId(),recipe.nodeType(),recipe.pluginVersion());
        try {
            var image=provider.implementation().render(new BookImageRendering.Request(title,author,seed,recipe.parameters(),background==null?null:background.png()));
            validateImage(image);
            return image.png();
        } catch(RuntimeException failure) {
            var cancelled=com.unifiedmedia.cms.pipeline.run.PipelineCancellationException.unwrap(failure);
            if(cancelled!=null)throw cancelled;
            if(failure instanceof java.util.concurrent.CancellationException)throw failure;
            throw new BookImageGenerationFailure();
        }
    }
    public static void validateImage(BookImageRendering.Image image){
        if(image==null)throw new IllegalArgumentException("图片补充插件未返回图片");
        try(var input=new javax.imageio.stream.MemoryCacheImageInputStream(new java.io.ByteArrayInputStream(image.png()))){
            var readers=javax.imageio.ImageIO.getImageReaders(input);
            if(!readers.hasNext())throw new IllegalArgumentException("封面插件未返回有效图片");
            var reader=readers.next();try{reader.setInput(input,true,true);
                if(!"png".equalsIgnoreCase(reader.getFormatName())||reader.getWidth(0)!=image.width()||reader.getHeight(0)!=image.height())throw new IllegalArgumentException("封面插件图片尺寸或格式不一致");
                var decoded=reader.read(0);if(decoded==null)throw new IllegalArgumentException("封面插件图片无法解码");decoded.flush();
            }finally{reader.dispose();}
        }catch(java.io.IOException invalid){throw new IllegalArgumentException("封面插件图片无法读取");}
    }
    public static Map<String,Object> legacyParameters(CoverStyleSettings options){
        var values=new LinkedHashMap<String,Object>();values.put("coverLayout",options.layout().name());values.put("coverPalette",options.palette().name());
        if(options.composition()!=null)values.put("coverComposition",options.composition().name());
        if(options.titleFont()!=null)values.put("coverTitleFont",options.titleFont().name());
        if(options.authorFont()!=null)values.put("coverAuthorFont",options.authorFont().name());
        if(options.decoration()!=null)values.put("coverDecoration",options.decoration().name());
        if(options.backgroundId()!=null)values.put("coverBackgroundId",options.backgroundId().toString());return Map.copyOf(values);
    }
}
