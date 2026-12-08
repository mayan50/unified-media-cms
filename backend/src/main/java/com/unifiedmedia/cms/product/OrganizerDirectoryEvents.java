package com.unifiedmedia.cms.product;

import org.springframework.stereotype.Component;
import jakarta.annotation.PreDestroy;
import java.nio.file.*;
import java.io.IOException;
import java.util.*;

/** JDK directory events, not periodic listing. One key per physical directory; no recursive subscriptions. */
@Component
public class OrganizerDirectoryEvents implements AutoCloseable {
    private WatchService service;
    private final Map<UUID,Path> rules=new HashMap<>();
    private final Map<Path,WatchKey> keys=new HashMap<>();
    public synchronized boolean isWatching(UUID id) {
        Path path=rules.get(id);WatchKey key=path==null?null:keys.get(path);
        return key!=null&&key.isValid();
    }
    public synchronized boolean ensure(UUID id,Path path) {
        try {
            Path directory=path.toRealPath();
            if(directory.equals(rules.get(id))&&keys.containsKey(directory)&&keys.get(directory).isValid())return false;
            if(service==null)service=FileSystems.getDefault().newWatchService();
            if(!keys.containsKey(directory)||!keys.get(directory).isValid())
                keys.put(directory,directory.register(service,StandardWatchEventKinds.ENTRY_CREATE,StandardWatchEventKinds.ENTRY_MODIFY,StandardWatchEventKinds.ENTRY_DELETE));
            rules.put(id,directory);return true;
        } catch(IOException|UnsupportedOperationException|SecurityException invalid) { throw new IllegalStateException("无法监听目录，请检查目录权限或改用定时整理"); }
    }
    public synchronized Set<UUID> changed() {
        var paths=new HashSet<Path>();
        if(service!=null)for(WatchKey key;(key=service.poll())!=null;){
            Path directory=(Path)key.watchable();if(!key.pollEvents().isEmpty())paths.add(directory);
            if(!key.reset()){keys.remove(directory);paths.add(directory);}
        }
        var result=new HashSet<UUID>();rules.forEach((id,path)->{if(paths.contains(path))result.add(id);});return Set.copyOf(result);
    }
    public synchronized void retain(Set<UUID> enabled) {
        rules.keySet().retainAll(enabled);
        keys.entrySet().removeIf(e->{if(rules.containsValue(e.getKey()))return false;e.getValue().cancel();return true;});
    }
    @PreDestroy @Override public synchronized void close() {
        keys.values().forEach(WatchKey::cancel);keys.clear();rules.clear();
        if(service!=null)try{service.close();}catch(IOException ignored){}finally{service=null;}
    }
}
