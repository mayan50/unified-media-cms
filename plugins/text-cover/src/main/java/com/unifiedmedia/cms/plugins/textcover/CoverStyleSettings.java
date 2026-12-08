package com.unifiedmedia.cms.plugins.textcover;

import java.util.*;

/** Private style vocabulary belongs to this plugin, not to the extension contract. */
record CoverStyleSettings(Layout layout,Palette palette,UUID backgroundId, Composition composition, Decoration decoration, Typeface titleFont, Typeface authorFont) {
    CoverStyleSettings(Layout layout,Palette palette,UUID backgroundId) { this(layout,palette,backgroundId,null,null); }
    enum Typeface { AUTO, SANS, SERIF, WENKAI, MASHAN, XIAOWEI, HUANGYOU, SMILEY, KUAILE, BUBBLES, GLITCH, PIXEL, BUNGEE, MAIYUAN, YOZAI }
    CoverStyleSettings(Layout l,Palette p,UUID b,Composition c,Decoration d){this(l,p,b,c,d,null,null);}
    enum Composition { PLAIN, SPLIT, SIDE, DIAGONAL, CIRCLES, ARCH, WINDOW, HORIZON, QUIET_CIRCLES, WAVES, ORBIT, STEPS, DIAMOND, GRID, RANDOM }
    enum Decoration { NONE, FRAME, RULES, BOOKMARK, CORNERS, DOTS, SINGLE, ROUNDED, BROKEN, ORNAMENT, SEAL, RANDOM }
    enum Layout { CLASSIC, MINIMAL, FRAME, TOP_CENTER, EDITORIAL, SPLIT, GEOMETRIC, VERTICAL, BOOKMARK, LABEL, STACKED, PICTURE, TITLE_LEFT, TITLE_RIGHT, COLUMNS, VERTICAL_RIGHT, VERTICAL_LEFT, RANDOM }
    enum Palette { INK, FOREST, SAND, PLUM, PAPER, TERRACOTTA, CHARCOAL, MIST, CELADON, WINE, DUSK, WARM_GREY, CORAL, PURPLE_GOLD, NAVY_CYAN, GRAPHITE_YELLOW, NAVY_COPPER, GREEN_GOLD, IVORY_RED, BURGUNDY_GOLD, DUST_BLUE, SAGE_CLAY, MIDNIGHT_BLUE, CLAY_SAND, ROSE_CREAM, LILAC_PLUM, RANDOM }
    static CoverStyleSettings from(Map<String,Object> values){
        if(!Set.of("coverLayout","coverPalette","coverBackgroundId","coverComposition","coverDecoration","coverTitleFont","coverAuthorFont").containsAll(values.keySet()))throw new IllegalArgumentException("文字封面包含未知参数");
        String background=Objects.toString(values.get("coverBackgroundId"),"");
        return new CoverStyleSettings(Layout.valueOf(Objects.toString(values.getOrDefault("coverLayout","CLASSIC"))),
            Palette.valueOf(Objects.toString(values.getOrDefault("coverPalette","INK"))),background.isBlank()?null:UUID.fromString(background),
            optional(values,"coverComposition",Composition.class),optional(values,"coverDecoration",Decoration.class),optional(values,"coverTitleFont",Typeface.class),optional(values,"coverAuthorFont",Typeface.class));
    }
    private static <E extends Enum<E>> E optional(Map<String,Object> values,String key,Class<E> type) {
        String value=Objects.toString(values.get(key),"");
        return value.isBlank()?null:Enum.valueOf(type,value);
    }
    boolean layered() { return layout==Layout.VERTICAL_RIGHT || layout==Layout.VERTICAL_LEFT || layout==Layout.TITLE_LEFT || layout==Layout.TITLE_RIGHT || layout==Layout.COLUMNS || composition!=null || decoration!=null || titleFont!=null || authorFont!=null; }
    Map<String,Object> values(){
        var result=new LinkedHashMap<String,Object>();result.put("coverLayout",layout.name());result.put("coverPalette",palette.name());
        if(composition!=null)result.put("coverComposition",composition.name());
        if(decoration!=null)result.put("coverDecoration",decoration.name());
        if(titleFont!=null)result.put("coverTitleFont",titleFont.name());
        if(authorFont!=null)result.put("coverAuthorFont",authorFont.name());
        if(backgroundId!=null)result.put("coverBackgroundId",backgroundId.toString());return Map.copyOf(result);
    }
}
