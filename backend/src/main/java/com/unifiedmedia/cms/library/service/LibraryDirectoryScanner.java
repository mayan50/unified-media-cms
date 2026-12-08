package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.entity.MediaLibraryDirectory;
import com.unifiedmedia.cms.repository.MediaLibraryDirectoryRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.library.store.StorageMetadataLocationStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.*;
import java.util.function.Consumer;

/** Reads directory entries and portable sidecars through the existing storage adapters, never book bodies. */
@Service
@RequiredArgsConstructor
public class LibraryDirectoryScanner {
    private final MediaLibraryDirectoryRepository directories;
    private final StorageNodeRepository nodes;
    private final StorageAdapterRegistry adapters;
    private final LibraryRestoreService restore;

    public UUID contentDirectory(UUID libraryId) {
        return directories.findByLibraryId(libraryId).stream().filter(d->"MEDIA_FORMAL".equals(d.getRole()))
                .map(MediaLibraryDirectory::getId).findFirst().orElseThrow(()->new IllegalArgumentException("请先配置资源所在目录"));
    }

    public Map<String,Object> scan(UUID libraryId, UUID directoryId, Runnable guard, Consumer<Map<String,Object>> progress) {
        MediaLibraryDirectory root=directories.findById(directoryId).orElseThrow();
        if(!libraryId.equals(root.getLibraryId()))throw new IllegalArgumentException("目录不属于本库");
        var node=nodes.findById(root.getStorageNodeId()).orElseThrow();var adapter=adapters.getAdapter(node.getProviderType());
        record Directory(String locator,String relative){}
        var queue=new ArrayDeque<Directory>();queue.add(new Directory(root.getRootPath(),""));
        var visited=new HashSet<String>();var manifests=new ArrayList<String>();var result=new LinkedHashMap<String,Object>();
        result.put("scanned",0);result.put("manifests",0);result.put("restored",0);result.put("skipped",0);result.put("missing",0);result.put("failed",0);
        var types=new TreeMap<String,Integer>();var errors=new ArrayList<String>();int files=0,mediaFiles=0;
        while(!queue.isEmpty()) {
            guard.run();var directory=queue.removeFirst();if(!visited.add(directory.locator()))continue;
            for(var file:adapter.listFiles(node,directory.locator())) {
                String relative=directory.relative().isEmpty()?file.getFileName():directory.relative()+"/"+file.getFileName();
                if(file.isDirectory()){if(!".umc".equals(file.getFileName()))queue.addLast(new Directory(file.getRemotePath(),relative));}
                else {files++;if(!WorkDirectoryLayout.isWorkSidecar(relative))mediaFiles++;if(WorkDirectoryLayout.isWorkManifest(relative))manifests.add(relative);}
            }
            result.put("scanned",files);result.put("manifests",manifests.size());progress.accept(new LinkedHashMap<>(result));
        }
        manifests.sort(String::compareTo);
        for(String manifest:manifests) {
            guard.run();
            try {
                var imported=restore.restoreFromDirectory(libraryId,directoryId,manifest);
                for(String key:List.of("restored","skipped","missing"))result.put(key,(int)result.get(key)+((Number)imported.get(key)).intValue());
                types.merge(imported.get("type").toString(),1,Integer::sum);
            } catch(com.unifiedmedia.cms.pipeline.run.PipelineCancellationException cancelled) {throw cancelled;}
            catch(RuntimeException failure) {
                result.put("failed",(int)result.get("failed")+1);
                if(errors.size()<50)errors.add(manifest+": "+Objects.toString(failure.getMessage(),failure.getClass().getSimpleName()));
            }
            result.put("types",new TreeMap<>(types));result.put("errors",List.copyOf(errors));progress.accept(new LinkedHashMap<>(result));
        }
        // Files outside a recognized sidecar package are intentionally not treated as novels.
        result.put("unclassified",Math.max(0,mediaFiles-(int)result.get("restored")-(int)result.get("skipped")));
        return result;
    }
}
