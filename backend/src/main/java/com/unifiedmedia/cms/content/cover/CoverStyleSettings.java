package com.unifiedmedia.cms.content.cover;

import java.util.Objects;

/** Persisted options, also suitable for an immutable effective Run configuration. */
public record CoverStyleSettings(Layout layout, Palette palette, java.util.UUID backgroundId,
                                 com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe recipe,
                                 Composition composition, Decoration decoration, Typeface titleFont, Typeface authorFont) {
    public enum Typeface { AUTO, SANS, SERIF, WENKAI, MASHAN, XIAOWEI, HUANGYOU, SMILEY, KUAILE, BUBBLES, GLITCH, PIXEL, BUNGEE, MAIYUAN, YOZAI }
    public CoverStyleSettings(Layout l,Palette p,java.util.UUID b,com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe r,Composition c,Decoration d){this(l,p,b,r,c,d,null,null);}
    public enum Composition { PLAIN, SPLIT, SIDE, DIAGONAL, CIRCLES, ARCH, WINDOW, HORIZON, QUIET_CIRCLES, WAVES, ORBIT, STEPS, DIAMOND, GRID, RANDOM }
    public enum Decoration { NONE, FRAME, RULES, BOOKMARK, CORNERS, DOTS, SINGLE, ROUNDED, BROKEN, ORNAMENT, SEAL, RANDOM }
    public enum Layout { CLASSIC, MINIMAL, FRAME, TOP_CENTER, EDITORIAL, SPLIT, GEOMETRIC, VERTICAL, BOOKMARK, LABEL, STACKED, PICTURE, TITLE_LEFT, TITLE_RIGHT, COLUMNS, VERTICAL_RIGHT, VERTICAL_LEFT, RANDOM }
    public enum Palette { INK, FOREST, SAND, PLUM, PAPER, TERRACOTTA, CHARCOAL, MIST, CELADON, WINE, DUSK, WARM_GREY, CORAL, PURPLE_GOLD, NAVY_CYAN, GRAPHITE_YELLOW, NAVY_COPPER, GREEN_GOLD, IVORY_RED, BURGUNDY_GOLD, DUST_BLUE, SAGE_CLAY, MIDNIGHT_BLUE, CLAY_SAND, ROSE_CREAM, LILAC_PLUM, RANDOM }
    public CoverStyleSettings(Layout layout, Palette palette,java.util.UUID backgroundId,com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe recipe) {this(layout,palette,backgroundId,recipe,null,null);}
    public CoverStyleSettings(Layout layout, Palette palette) { this(layout, palette, null,null); }
    public CoverStyleSettings(Layout layout, Palette palette,java.util.UUID backgroundId) {this(layout,palette,backgroundId,null);}
    public CoverStyleSettings withRecipe(com.unifiedmedia.cms.pipeline.spi.GeneratedImageRecipe value){return new CoverStyleSettings(layout,palette,backgroundId,value,composition,decoration,titleFont,authorFont);}
    /** Only editor-safe style fields, never the opaque plugin recipe. */
    public CoverStyleSettings forEditing() {
        var values=recipe==null?java.util.Map.<String,Object>of():recipe.parameters();
        return new CoverStyleSettings(layout,palette,backgroundId,null,
            composition!=null?composition:optional(values,"coverComposition",Composition.class),
            decoration!=null?decoration:optional(values,"coverDecoration",Decoration.class),
            titleFont!=null?titleFont:optional(values,"coverTitleFont",Typeface.class),authorFont!=null?authorFont:optional(values,"coverAuthorFont",Typeface.class));
    }
    public static CoverStyleSettings fromParameters(java.util.Map<String,Object> values){return new CoverStyleSettings(
        Layout.valueOf(java.util.Objects.toString(values.getOrDefault("coverLayout","CLASSIC"))),
        Palette.valueOf(java.util.Objects.toString(values.getOrDefault("coverPalette","INK"))),
        background(java.util.Objects.toString(values.get("coverBackgroundId"),"")),null,
        optional(values,"coverComposition",Composition.class),optional(values,"coverDecoration",Decoration.class),optional(values,"coverTitleFont",Typeface.class),optional(values,"coverAuthorFont",Typeface.class));}
    private static <E extends Enum<E>> E optional(java.util.Map<String,Object> values,String key,Class<E> type) {
        String value=Objects.toString(values.get(key),"");return value.isBlank()?null:Enum.valueOf(type,value);
    }
    public static java.util.UUID background(String value) {
        if (value == null || value.isEmpty()) return null;
        try {
            var id=java.util.UUID.fromString(value);
            if (!id.toString().equalsIgnoreCase(value)) throw new IllegalArgumentException();
            return id;
        } catch (RuntimeException invalid) {throw new IllegalArgumentException("封面背景资源ID不合法");}
    }

    public CoverStyleSettings {
        Objects.requireNonNull(layout, "封面排版不能为空");
        Objects.requireNonNull(palette, "封面配色不能为空");
    }

    public static CoverStyleSettings defaults() {
        return new CoverStyleSettings(Layout.CLASSIC, Palette.INK);
    }

    /** Null override means live inheritance until a Run freezes the returned value. */
    public static CoverStyleSettings effective(CoverStyleSettings global, CoverStyleSettings override) {
        return override != null ? override : Objects.requireNonNull(global);
    }
}
