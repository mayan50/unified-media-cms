package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.storage.StoragePaths;
import java.util.*;

/** Explicit file selection, never a substitute parent-directory scan at execution time. */
public final class SelectedOrganizerInputs {
    public static final String KEY="product.selectedInputs";
    /** 目录扫描批次派发前固化的计划输入清单键（与显式选择清单同构）。 */
    public static final String PLANNED_KEY="product.plannedInputs";
    private SelectedOrganizerInputs() {}
    public static List<VfsFile> select(StorageNode node,List<VfsFile> current,List<String> requested,Set<MediaFormat> formats){
        if(requested.isEmpty())throw new IllegalArgumentException("请选择要整理的文件");
        var available=new LinkedHashMap<String,VfsFile>();
        current.stream().filter(f->!f.isDirectory()).forEach(f->available.put(StoragePaths.resource(node,f.getRemotePath()),f));
        var result=new ArrayList<VfsFile>();var seen=new HashSet<String>();
        for(String path:requested){
            String key=StoragePaths.resource(node,path);
            if(!seen.add(key))throw new IllegalArgumentException("所选文件重复，请刷新后重新选择");
            var file=available.get(key);
            if(file==null)throw new IllegalArgumentException("所选文件已变化或不在当前目录，请刷新后重新选择");
            if(!formats.contains(file.getFormat()))throw new IllegalArgumentException("所选文件格式不支持，请重新选择");
            result.add(file);
        }
        return List.copyOf(result);
    }
    public static List<Map<String,Object>> freeze(List<VfsFile> files){
        return files.stream().map(f->{var item=new LinkedHashMap<String,Object>();
            item.put("path",f.getRemotePath());item.put("name",f.getFileName());item.put("format",f.getFormat().name());
            if(f.getSize()!=null)item.put("size",f.getSize());
            if(f.getLastModifiedTime()!=null)item.put("modified",f.getLastModifiedTime());
            return (Map<String,Object>)item;
        }).toList();
    }
    public static List<VfsFile> restore(StorageNode node,Object raw){
        if(!(raw instanceof List<?> list)||list.isEmpty())throw new IllegalStateException("所选文件快照不合法");
        var result=new ArrayList<VfsFile>();var seen=new HashSet<String>();
        for(Object value:list){
            if(!(value instanceof Map<?,?> item)||!(item.get("path") instanceof String path)||!(item.get("name") instanceof String name)
                ||name.isBlank()||!(item.get("format") instanceof String format))throw new IllegalStateException("所选文件快照不合法");
            String canonical=StoragePaths.resource(node,path);StoragePaths.requireFile(node,canonical);
            if(!seen.add(canonical))throw new IllegalStateException("所选文件快照重复");
            MediaFormat type;try{type=MediaFormat.valueOf(format);}catch(RuntimeException e){throw new IllegalStateException("所选文件格式快照不合法");}
            if(type==MediaFormat.UNKNOWN)throw new IllegalStateException("所选文件格式快照不合法");
            result.add(VfsFile.builder().storageNodeId(node.getId()).providerType(node.getProviderType()).remotePath(canonical)
                .fileName(name).format(type).size(number(item.get("size"))).lastModifiedTime(number(item.get("modified"))).build());
        }
        return List.copyOf(result);
    }
    private static Long number(Object value){
        if(value==null)return null;
        if(!(value instanceof Number n)||n.longValue()<0)throw new IllegalStateException("所选文件属性快照不合法");
        return n.longValue();
    }
    /** FIX-01 复核六轮（批次总量与未派发数）：只读计数——显式选择清单
     *  （{@link #KEY}）优先，其次目录扫描派发前固化的计划清单
     *  （{@link #PLANNED_KEY}）；两者都不在＝{@code null}（无计划快照的
     *  历史记录、尚未完成冻结的进行中批次按未知展示）。不校验、不修复、
     *  不触发任何读取——与冻结清单同源即可。 */
    public static Long plannedTotal(Map<String,Object> configs){
        if(configs==null)return null;
        var selected=configs.get(KEY);
        if(selected instanceof List<?> list&&!list.isEmpty())return (long)list.size();
        var planned=configs.get(PLANNED_KEY);
        if(planned instanceof List<?> list&&!list.isEmpty())return (long)list.size();
        return null;
    }
}
