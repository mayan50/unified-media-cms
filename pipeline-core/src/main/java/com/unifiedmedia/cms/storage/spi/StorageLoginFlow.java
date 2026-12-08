package com.unifiedmedia.cms.storage.spi;

import java.util.Arrays;
import java.util.Map;

/** Ephemeral login session. Only Snapshot is public; credentials never cross the HTTP boundary. */
public interface StorageLoginFlow extends AutoCloseable {
    enum State { WAITING, SCANNED, AUTHORIZED, EXPIRED, CANCELLED }
    record Snapshot(State state, String account, boolean qrAvailable) { }
    Snapshot poll();
    default byte[] qrImage() { throw new UnsupportedOperationException(); }
    Credentials credentials();
    @Override void close();

    final class Credentials implements AutoCloseable {
        private final Map<String,Object> ordinary;
        private final Map<String,char[]> sensitive;
        public Credentials(Map<String,Object> ordinary,Map<String,char[]> sensitive) {
            this.ordinary=Map.copyOf(ordinary);
            var copy=new java.util.LinkedHashMap<String,char[]>();
            sensitive.forEach((key,value)->copy.put(key,value.clone()));
            this.sensitive=Map.copyOf(copy);
        }
        public Map<String,Object> ordinary(){return ordinary;}
        /** Caller must not retain arrays; they are wiped when this result closes. */
        public Map<String,char[]> sensitive(){return sensitive;}
        @Override public void close(){sensitive.values().forEach(v->Arrays.fill(v,'\0'));}
        @Override public String toString(){return "StorageLoginCredentials{***}";}
    }
}
