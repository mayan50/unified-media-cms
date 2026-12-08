package com.unifiedmedia.cms.plugins.textcover;

import com.unifiedmedia.cms.organizer.spi.BookImagePlugin;
import com.unifiedmedia.cms.pipeline.core.ConfigFieldDef;
import org.pf4j.Extension;
import java.util.*;

@Extension
public final class TextCoverImagePlugin implements BookImagePlugin {
    private final BookCoverRenderer renderer = new BookCoverRenderer();
    @Override public Declaration declaration() {
        return new Declaration("extension.text-cover.generate", "文字封面", "缺少封面时，根据最终书名和作者生成文字封面", Set.of());
    }
    // Preserve the recipe identifier; it is no longer resolved through the node registry.
    @Override public String recipeId() { return "TextCoverNode"; }
    @Override public List<ConfigFieldDef> configuration() { return List.of(
            ConfigFieldDef.select("coverLayout", "排版", "CLASSIC", Arrays.stream(CoverStyleSettings.Layout.values()).map(Enum::name).toList()),
            ConfigFieldDef.select("coverPalette", "配色", "INK", Arrays.stream(CoverStyleSettings.Palette.values()).map(Enum::name).toList()),
            ConfigFieldDef.select("coverComposition", "背景构图", "", java.util.stream.Stream.concat(java.util.stream.Stream.of(""),Arrays.stream(CoverStyleSettings.Composition.values()).map(Enum::name)).toList()),
            ConfigFieldDef.select("coverTitleFont","书名字体","",java.util.stream.Stream.concat(java.util.stream.Stream.of(""),Arrays.stream(CoverStyleSettings.Typeface.values()).map(Enum::name)).toList()),
            ConfigFieldDef.select("coverAuthorFont","作者字体","",java.util.stream.Stream.concat(java.util.stream.Stream.of(""),Arrays.stream(CoverStyleSettings.Typeface.values()).map(Enum::name)).toList()),
            ConfigFieldDef.select("coverDecoration", "装饰", "", java.util.stream.Stream.concat(java.util.stream.Stream.of(""),Arrays.stream(CoverStyleSettings.Decoration.values()).map(Enum::name)).toList()),
            ConfigFieldDef.text("coverBackgroundId", "背景资源", "")); }
    @Override public String configurationEditor() { return "cover-style"; }
    @Override public void validateConfiguration(Map<String, Object> parameters) { CoverStyleSettings.from(parameters); }
    @Override public Map<String, Object> effectiveParameters(UUID seed, Map<String, Object> parameters) {
        return renderer.effectiveOptions(seed, CoverStyleSettings.from(parameters)).values();
    }
    @Override public Image render(Request request) {
        return new Image(renderer.render(request.title(), request.author(), request.seed(),
                CoverStyleSettings.from(request.parameters()), request.background()), BookCoverRenderer.OUTPUT_WIDTH, BookCoverRenderer.OUTPUT_HEIGHT);
    }
}
