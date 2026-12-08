package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.product.*;
import com.unifiedmedia.cms.library.text.TextFragmentEvidence;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;
import java.nio.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.*;

@RestController @RequiredArgsConstructor
@RequestMapping("/api/products/novel-organizer/fragment-preview")
public class FragmentPreviewController {
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final TemporaryFileService temporary;
    @org.springframework.beans.factory.annotation.Autowired
    private OrganizerInputPreviewService inputPreviews;
    public record Request(ProductJobRequest.StoragePath input,List<String> selectedPaths,UUID directoryPreviewId) {
        public Request(ProductJobRequest.StoragePath input,List<String> selectedPaths) { this(input,selectedPaths,null); }
    }
    @PostMapping
    public Map<String,Object> preview(@RequestBody Request request) {
        if(request.input()==null||request.input().storageNodeId()==null||request.input().path()==null)throw new IllegalArgumentException("请选择来源目录");
        var node=nodes.findById(request.input().storageNodeId()).orElseThrow();
        if(Boolean.TRUE.equals(node.getIsMaintaining()))throw new IllegalArgumentException("来源节点正在维护");
        var adapter=adapters.getAdapter(node.getProviderType());String root=adapter.canonicalPath(node,request.input().path());
        var selected=request.selectedPaths()==null?null:new HashSet<>(request.selectedPaths());
        if(selected!=null&&(selected.size()>200||selected.size()!=request.selectedPaths().size()))throw new IllegalArgumentException("所选范围无效");
        if(request.directoryPreviewId()!=null&&selected!=null)throw new IllegalArgumentException("目录预览不能与手动文件选择混用");
        var entries=request.directoryPreviewId()==null?adapter.listFiles(node,root):inputPreviews.resolve(request.directoryPreviewId(),node,request.input().path());
        var warnings=new ArrayList<String>();var buckets=new LinkedHashMap<String,List<Map<String,Object>>>();
        // 人工归组的文件清单与自动候选同一个来源、同一次真实读数：指纹由服务端按字节计算，
        // 冲突/无线索的文件也保留给用户在原整理入口手动选择，不由前端或 SQL 编造归组结果。
        var files=new ArrayList<Map<String,Object>>();
        int inspected=0;long total=0;
        for(var file:entries) {
            if(file.isDirectory()||!file.getFileName().toLowerCase(Locale.ROOT).endsWith(".txt")||selected!=null&&!selected.contains(file.getRemotePath()))continue;
            if(++inspected>128){warnings.add("仅检查所选范围前128份TXT，请缩小选择范围后继续");break;}
            if(file.getSize()!=null&&file.getSize()>20L*1024*1024){warnings.add(file.getFileName()+" 超过20MiB，未检查");continue;}
            Path local=null;
            try {
                local=adapter.downloadToSandbox(node,file,"fragment-preview-"+UUID.randomUUID());byte[] bytes;
                try(var in=Files.newInputStream(local)){bytes=in.readNBytes(20*1024*1024+1);}
                if(bytes.length>20*1024*1024){warnings.add(file.getFileName()+" 超过20MiB，未检查");continue;}
                total+=bytes.length;if(total>64L*1024*1024){warnings.add("本次检查已达64MiB，请缩小选择范围");break;}
                if(bytes.length==0){warnings.add(file.getFileName()+" 为空文件，未列为可确认分段");continue;}
                String body;try {body=com.unifiedmedia.cms.library.text.TextAssemblyService.decode(bytes);}
                catch(IllegalArgumentException malformed){body="";warnings.add(file.getFileName()+" 的标题正文编码未核实，仅参考文件名");}
                var evidence=TextFragmentEvidence.inspect(file.getFileName(),body);
                var item=new LinkedHashMap<String,Object>();item.put("path",file.getRemotePath());item.put("name",file.getFileName());item.put("sha256",DigestUtil.computeBytesHash(bytes));
                item.put("ordinal",evidence.ordinal());item.put("kind",evidence.kind());item.put("suggestedTitle",evidence.baseTitle());
                item.put("strength",evidence.strength());item.put("evidence",evidence.evidence());
                item.put("note",switch(evidence.strength()) {
                    case "CONFLICT" -> "文件名与首行序号冲突，未自动分组；请按正文核对后手动确认";
                    case "NONE" -> "未发现分段线索，请按正文核对题名与顺序";
                    case "WEAK" -> "只有文件名尾号线索，请确认属于同一部作品";
                    default -> "";
                });
                files.add(item);
                if(evidence.baseTitle()==null||"CONFLICT".equals(evidence.strength())){if("CONFLICT".equals(evidence.strength()))warnings.add(file.getFileName()+" 文件名与首行序号冲突，未自动分组");continue;}
                String key=evidence.baseTitle()+"\n"+evidence.kind();
                buckets.computeIfAbsent(key,k->new ArrayList<>()).add(item);
            } catch(java.io.IOException failed){warnings.add(file.getFileName()+" 读取失败，未检查");}
            finally{if(local!=null&&!adapter.isLocalZeroCopy())temporary.releaseFile(local);}
        }
        var groups=new ArrayList<Map<String,Object>>();
        for(var bucket:buckets.entrySet())if(bucket.getValue().size()>1) {
            var items=bucket.getValue();items.sort(Comparator.comparingInt(m->((Number)m.get("ordinal")).intValue()));
            String title=bucket.getKey().split("\n",2)[0];var issues=new ArrayList<String>();
            if(items.stream().anyMatch(m->!"STRONG".equals(m.get("strength"))))issues.add("存在仅文件名尾号线索，请确认这些文件属于同一部作品");
            if(items.stream().map(m->m.get("ordinal")).distinct().count()!=items.size())issues.add("存在重复序号，可能属于不同版本；请取消本组或修正顺序");
            issues.add("编号顺序不证明正文连续完整；不会自动合并或删除原件");
            groups.add(Map.of("key",DigestUtil.computeBytesHash(bucket.getKey().getBytes(StandardCharsets.UTF_8)),"title",title,"files",items,"warnings",issues));
        }
        return Map.of("groups",groups,"warnings",warnings,"files",files);
    }
}
