package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.pipeline.core.*;
import java.util.*;

/** One effective metadata projection for routing and explicit publication templates. */
public final class OutputPathContext {
    private OutputPathContext() {}
    public static Map<String,Object> asset(AssetDraft draft,BookDetailDraft detail,UUID assetId) {
        var fields=new LinkedHashMap<String,Object>();
        String title=segment(draft==null ? null : draft.getTitle());
        String author=segment(draft==null ? null : draft.getAuthor());
        if (title.isBlank()) title="未命名作品";
        if (author.isBlank() && assetId!=null) title = OutputPathSegment.bound(title+"-"+assetId.toString().substring(0,8));
        fields.put("title",title);fields.put("author",author);
        fields.put("id",assetId == null ? "" : assetId.toString());
        fields.put("year",draft == null || draft.getPublishYear() == null ? "" : draft.getPublishYear().toString());
        fields.put("series",segment(detail == null ? null : detail.getSeriesName()));
        var tags=new TreeSet<String>(); var categories=new TreeSet<String>();
        if(draft!=null) { tags.addAll(draft.getPendingTagNames());tags.addAll(draft.getCurrentTags());
            categories.addAll(draft.getPendingCategoryNames());categories.addAll(draft.getCurrentCategories()); }
        fields.put("tags",tags.stream().map(OutputPathContext::segment).toList());
        fields.put("categories",categories.stream().map(OutputPathContext::segment).toList());
        fields.put("publisher",segment(detail==null ? null : detail.getPublisher()));
        fields.put("language",segment(detail==null ? null : detail.getLanguage()));
        fields.put("mediaType",draft==null || draft.getMediaType()==null ? "BOOK" : draft.getMediaType());
        return Map.copyOf(fields);
    }
    public static List<Map<String,String>> variableCatalog() {
        var fields=new ArrayList<Map<String,String>>();
        for(String key:List.of("title","author","series","year","mediaType","id"))
            fields.add(Map.of("name","asset."+key,"scope","common","type","text"));
        for(String key:List.of("tags","categories")) fields.add(Map.of("name","asset."+key,"scope","common","type","list"));
        for(String key:List.of("fileName","ext")) fields.add(Map.of("name","material."+key,"scope","common","type","text"));
        for(String key:List.of("publisher","language","series","seriesNumber")) fields.add(Map.of("name","book."+key,"scope","book","type","text"));
        for(String key:List.of("volume","chapter","organization","group")) fields.add(Map.of("name","comic."+key,"scope","comic","type","text"));
        return List.copyOf(fields);
    }

    /** Complete, non-persistent examples for automatic feedback in the rule editor. */
    public static Map<String,Object> sample(String mediaType) {
        String extension=switch(mediaType) {case "COMIC" -> "cbz";case "VIDEO" -> "mp4";case "MUSIC" -> "mp3";case "AUDIO" -> "m4b";case "IMAGE" -> "jpg";default -> "epub";};
        return variables(Map.of("title","示例作品","author","示例作者","series","示例系列","year","2026",
                "mediaType",mediaType,"id","sample-work","categories",List.of("奇幻"),"tags",List.of("冒险","成长")),
                "正文."+extension,
                Map.of("publisher","示例出版社","language","中文","series","示例系列","seriesNumber","2"),
                Map.of("volume","2","chapter","10","organization","VOLUME","group","示例版本"));
    }

    public static Map<String,Object> book(BookDetailDraft detail) {
        return Map.of("publisher",segment(detail==null?null:detail.getPublisher()),
                "language",segment(detail==null?null:detail.getLanguage()),
                "series",segment(detail==null?null:detail.getSeriesName()),
                "seriesNumber",detail==null||detail.getSeriesNumber()==null?"":detail.getSeriesNumber().toString());
    }

    /** Shared preview/collection variables; unknown metadata is empty, never inferred.
     *  material 只提供文件名与扩展名：角色分目录变量 material.role 已彻底退出用户路径规则，
     *  封面／正文／附属资源的内部用途由发布命令自己判定，不经过模板上下文。 */
    public static Map<String,Object> variables(Map<String,Object> metadata, String filename,
                                                Map<String,Object> book, Map<String,Object> comic) {
        var asset=new LinkedHashMap<String,Object>();
        for(String key:List.of("title","author","series","year","mediaType","publisher","language","id")) {
            Object value=metadata.get(key); asset.put(key,segment(value==null?"":String.valueOf(value)));
        }
        if (asset.get("title").toString().isBlank()) asset.put("title","未命名作品");
        for(String key:List.of("tags","categories")) {
            Object value=metadata.get(key);
            asset.put(key,value instanceof Collection<?> list ? list.stream().map(v->segment(String.valueOf(v))).sorted().toList() : List.of());
        }
        int originalDot=filename.lastIndexOf('.');
        String extension=originalDot<0?"":filename.substring(originalDot+1).toLowerCase(java.util.Locale.ROOT);
        String safeName=extension.matches("[a-z0-9]{1,12}")
                ?OutputPathSegment.fileName(OutputPathSegment.sanitize(filename.substring(0,originalDot),"未命名文件"),extension)
                :OutputPathSegment.sanitize(filename,"未命名文件");
        int dot=safeName.lastIndexOf('.');String ext=dot<0?"":safeName.substring(dot+1);
        return Map.of("asset",asset,"book",book,"comic",comic,
                "material",Map.of("fileName",safeName,"ext",ext));
    }

    private static String segment(String value) {
        if (value==null) return "";
        return OutputPathSegment.sanitize(value, "");
    }
}
