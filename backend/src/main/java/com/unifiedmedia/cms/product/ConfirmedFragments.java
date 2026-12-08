package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** An explicit, content-bound declaration; file name suggestions alone never establish work ownership. */
public final class ConfirmedFragments {
    public static final String KEY="organizer.confirmedFragments";
    private ConfirmedFragments() {}
    public record File(String path,String sha256,int ordinal,String kind) {}
    public record Group(String key,String title,List<File> files) {}
    public record Part(String cohort,String title,String path,String sha256,int ordinal,String kind,List<Integer> expectedOrdinals) {}

    public static List<Part> freeze(UUID node,List<Group> groups,List<VfsFile> selected) {
        if(groups==null||groups.isEmpty())return List.of();
        if(groups.size()>32)throw new IllegalArgumentException("一次最多确认32组分段");
        Map<String,VfsFile> allowed=new HashMap<>();selected.forEach(f->allowed.put(f.getRemotePath(),f));
        var seen=new HashSet<String>();var result=new ArrayList<Part>();
        for(var group:groups) {
            if(group.title()==null||group.title().isBlank()||group.title().length()>500||group.files()==null||group.files().size()<2||group.files().size()>128)
                throw new IllegalArgumentException("分段需至少两份TXT、明确作品名及顺序");
            var ordinals=new TreeSet<Integer>();String kind=group.files().get(0).kind();
            if(!Set.of("PART","CHAPTER","VOLUME").contains(kind))throw new IllegalArgumentException("分段组织方式无效");
            String parent=null;
            for(var file:group.files()) {
                var source=allowed.get(file.path());
                if(source==null||source.getFormat()!=com.unifiedmedia.cms.pipeline.core.MediaFormat.TXT||!seen.add(file.path()))
                    throw new IllegalArgumentException("分段不属于本次所选TXT，或同一文件重复归组");
                if(file.sha256()==null||!file.sha256().matches("[a-f0-9]{64}")||file.ordinal()<1||file.ordinal()>9999||!ordinals.add(file.ordinal())||!kind.equals(file.kind()))
                    throw new IllegalArgumentException("分段指纹、序号或组织方式无效");
                int slash=file.path().lastIndexOf('/');String folder=slash<0?"":file.path().substring(0,slash);
                if(parent!=null&&!parent.equals(folder))throw new IllegalArgumentException("分段确认暂限定同一来源目录，不能混入另一目录版本");
                parent=folder;
            }
            String title=group.title().trim();String cohort=DigestUtil.computeBytesHash((node+"\n"+parent+"\n"+title+"\n"+kind).getBytes(StandardCharsets.UTF_8));
            for(var file:group.files())result.add(new Part(cohort,title,file.path(),file.sha256(),file.ordinal(),kind,List.copyOf(ordinals)));
        }
        return List.copyOf(result);
    }
}
