package com.unifiedmedia.cms.plugin;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.function.Supplier;

/** Public search/page evidence only. Never stores credentials, model replies or task decisions. */
@Service
public class InternetEvidenceCache {
    private final JdbcTemplate jdbc;
    private final Object[] locks = new Object[32];
    public InternetEvidenceCache(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
        for (int i=0;i<locks.length;i++) locks[i]=new Object();
    }
    public static String key(String identity) {
        try {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(identity.getBytes(StandardCharsets.UTF_8)));}
        catch (java.security.NoSuchAlgorithmException impossible) {throw new IllegalStateException(impossible);}
    }
    public java.util.Map<String,Object> summary() {
        Long count=jdbc.queryForObject("SELECT count(*) FROM internet_evidence_cache WHERE expires_at>now()",Long.class);
        return java.util.Map.of("enabled",true,"ttlSeconds",86400,"count",count==null?0:count);
    }
    /** Single flight inside this application; failures and empty evidence are never cached. */
    public String readThrough(String key, Supplier<String> fetch) {
        synchronized (locks[Math.floorMod(key.hashCode(),locks.length)]) {
            var cached=jdbc.query("SELECT payload FROM internet_evidence_cache WHERE cache_key=? AND expires_at>now()",
                    (rs,n)->rs.getString(1),key);
            if (!cached.isEmpty()) return cached.get(0);
            String payload=fetch.get();
            if (payload!=null && !payload.isBlank() && !payload.equals("[]")
                    && payload.getBytes(StandardCharsets.UTF_8).length<=2*1024*1024) {
                jdbc.update("INSERT INTO internet_evidence_cache(cache_key,payload,expires_at) VALUES (?,?,now()+interval '24 hours') ON CONFLICT(cache_key) DO UPDATE SET payload=excluded.payload,expires_at=excluded.expires_at",key,payload);
                jdbc.update("DELETE FROM internet_evidence_cache WHERE expires_at<=now()");
            }
            return payload;
        }
    }
}
