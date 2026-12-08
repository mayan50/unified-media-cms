package com.unifiedmedia.cms.pipeline.spi;
import java.util.*;

/** One invocation only. Values contain no credentials/references; borrowed secrets are wiped on close. */
public final class PluginCallConfiguration implements AutoCloseable {
    private final Map<String,Object> values;
    private final Map<String,byte[]> credentials;
    private boolean closed;
    public PluginCallConfiguration(Map<String,Object> values,Map<String,byte[]> credentials){
        var safe=new LinkedHashMap<String,Object>();values.forEach((key,value)->safe.put(key,value instanceof List<?> list?List.copyOf(list):value));
        this.values=Collections.unmodifiableMap(safe);this.credentials=new LinkedHashMap<>(credentials);
    }
    public Map<String,Object> values(){requireOpen();return values;}
    public Set<String> credentialKeys(){requireOpen();return Set.copyOf(credentials.keySet());}
    public byte[] secret(String key){requireOpen();return credentials.get(key);}
    private void requireOpen(){if(closed)throw new IllegalStateException("插件调用配置已释放");}
    @Override public void close(){closed=true;credentials.values().forEach(bytes->Arrays.fill(bytes,(byte)0));credentials.clear();}
    @Override public String toString(){return "PluginCallConfiguration{content=***}";}
}
