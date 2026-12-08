package com.unifiedmedia.cms.library.text;

import java.util.*;

/** Portable selection is a path+content claim, never a foreign database UUID. */
public final class TextAssemblySelection {
    private TextAssemblySelection() {}
    /** Local selection is rebuilt from portable path/hash; never export a database row identity. */
    public static Map<String,Object> portableTraits(Map<String,Object> source) {
        var result=new LinkedHashMap<String,Object>(source==null?Map.of():source);
        result.remove("preferredReadingFileId");
        result.remove("textAssemblySelectionIssue");
        result.remove("textAssemblySelectionRevision");
        return result;
    }
    public record Candidate(UUID fileId,String relativePath,String sha256) {}
    public record Result(Map<String,Object> traits,String issue) {}

    public static boolean shouldRemap(boolean existing,Map<String,Object> traits,int revision,int manifestRevision) {
        if (!existing) return true;
        return !traits.containsKey("preferredReadingFileId") && traits.containsKey("textAssemblySelectionIssue")
                && traits.get("textAssemblySelectionRevision") instanceof Number failedRevision
                && failedRevision.intValue()==revision && revision==manifestRevision;
    }

    public static Result remap(Map<String,Object> source,List<Candidate> files) {
        var traits=new LinkedHashMap<String,Object>(source==null?Map.of():source);
        traits.remove("preferredReadingFileId");
        traits.remove("textAssemblySelectionIssue");
        Object selection=traits.get("readingSelection");
        if(!(selection instanceof Map<?,?>)&&!(traits.get("textAssembly") instanceof Map<?,?>))return new Result(traits,null);
        Map<?,?> assembly=selection instanceof Map<?,?> chosen?chosen:(Map<?,?>)traits.get("textAssembly");
        Object path=assembly.get(selection instanceof Map<?,?>?"rootRelativePath":"outputRelativePath"),hash=assembly.get("sha256");
        if(!(path instanceof String relative)||relative.isBlank()||!(hash instanceof String sha)||!sha.matches("[a-f0-9]{64}"))
            return failed(traits,"选用正文的相对路径或内容指纹缺失，未选用旧设备文件标识");
        var matched=files.stream().filter(f->relative.equals(f.relativePath())&&sha.equals(f.sha256())).toList();
        if(matched.size()!=1)return failed(traits,matched.isEmpty()?"选用正文未找到或指纹不一致，原件仍保留":"选用正文出现多个位置匹配，未自动选用");
        traits.put("preferredReadingFileId",matched.get(0).fileId().toString());
        return new Result(traits,null);
    }
    private static Result failed(Map<String,Object> traits,String issue) {
        traits.put("textAssemblySelectionIssue",issue);
        return new Result(traits,issue);
    }
}
