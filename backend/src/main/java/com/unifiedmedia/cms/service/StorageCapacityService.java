package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.content.BookContentLocation;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageMetrics;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageRoutingRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;

/** Capacity shown for actual configured local destinations, or the remote provider's quota. */
@Service @RequiredArgsConstructor
public class StorageCapacityService {
    private final StorageAdapterRegistry adapters;
    private final StorageRoutingRepository routes;
    private final BookContentLocation resources;

    public record Directory(String path,long totalCapacity,long usedCapacity,long availableCapacity,String state) {}
    /**
     * 容量快照。capturedAt/stale/refreshFailed 只描述展示查询：stale 表示当前展示的是上次成功值，
     * 本次刷新失败；发布前容量校验不读这份快照。
     */
    public record Capacity(long totalCapacity,long usedCapacity,long availableCapacity,String state,
                           List<Directory> directories,long capturedAt,boolean stale,boolean refreshFailed) {}

    /** 该节点实际配置的容量目录；本地节点未指定目录时不猜测磁盘。 */
    public List<String> directories(StorageNode node) {
        if(!"LOCAL".equals(node.getProviderType()))return List.of();
        var paths=new LinkedHashSet<>(resources.capacityDirectories(node));
        for(var route:routes.findAll())if(route.getPrimaryNode()!=null && route.getOutputDirectory()!=null && route.getPrimaryNode().getId().equals(node.getId()))paths.add(route.getOutputDirectory());
        return List.copyOf(paths);
    }

    /** 实时探测；发布前容量与阈值判断走这里，不经过展示缓存。 */
    public Capacity read(StorageNode node) {
        return read(node,directories(node));
    }

    public Capacity read(StorageNode node,List<String> directories) {
        long capturedAt=System.currentTimeMillis();
        if(!"LOCAL".equals(node.getProviderType())){
            var value=probe(node,null);
            return new Capacity(value.totalCapacity(),value.usedCapacity(),value.availableCapacity(),value.state(),List.of(),capturedAt,false,"FAILED".equals(value.state()));
        }
        if(directories.isEmpty())return new Capacity(-1,-1,-1,"NO_DIRECTORY",List.of(),capturedAt,false,false);
        var entries=new ArrayList<Directory>();
        for(String path:directories){var value=probe(node,path);entries.add(new Directory(path,value.totalCapacity(),value.usedCapacity(),value.availableCapacity(),value.state()));}
        if(entries.size()==1){var d=entries.get(0);return new Capacity(d.totalCapacity(),d.usedCapacity(),d.availableCapacity(),d.state(),List.copyOf(entries),capturedAt,false,"FAILED".equals(d.state()));}
        return new Capacity(-1,-1,-1,"DIRECTORIES",List.copyOf(entries),capturedAt,false,entries.stream().anyMatch(d->"FAILED".equals(d.state())));
    }

    private Directory probe(StorageNode node,String path) {
        try {
            var adapter=adapters.getAdapter(node.getProviderType());
            StorageMetrics value=path==null?adapter.getStorageMetrics(node):adapter.getStorageMetrics(node,path);
            return new Directory(path,value.totalCapacity(),value.usedCapacity(),value.availableCapacity(),value.availableCapacity()>=0?"READY":"UNKNOWN");
        }catch(UnsupportedOperationException unsupported){return new Directory(path,-1,-1,-1,"UNSUPPORTED");}
        catch(RuntimeException failed){return new Directory(path,-1,-1,-1,"FAILED");}
    }
}
