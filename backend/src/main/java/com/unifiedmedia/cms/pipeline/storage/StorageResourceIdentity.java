package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;
import java.nio.file.*;
import java.net.URI;
import java.util.Objects;

/** Conservative address equality across duplicate connection IDs; never compares credentials. */
public final class StorageResourceIdentity {
    private StorageResourceIdentity() { }
    public static boolean sameRemoteConnection(StorageConnection a,StorageConnection b) {
        String x=a.getProviderType(),y=b.getProviderType();
        if ("WEBDAV".equals(x) && "WEBDAV".equals(y))
            return sameEndpoint(a.getConfig().get("url"),b.getConfig().get("url"));
        if (("S3".equals(x)||"MINIO".equals(x)) && ("S3".equals(y)||"MINIO".equals(y)))
            return a.getConfig().get("bucket")!=null && Objects.equals(a.getConfig().get("bucket"),b.getConfig().get("bucket"))
                    && sameEndpoint(a.getConfig().get("endpoint"),b.getConfig().get("endpoint"))
                    && Objects.equals(a.getConfig().get("region"),b.getConfig().get("region"));
        return false;
    }
    private static boolean sameEndpoint(Object a,Object b) {
        if (!(a instanceof String x) || !(b instanceof String y) || x.isBlank() || y.isBlank()) return false;
        return endpoint(x).equals(endpoint(y));
    }
    private static String endpoint(String raw) {
        try {
            var uri=URI.create(raw).normalize();
            if (uri.getHost()==null || uri.getScheme()==null) return raw;
            String scheme=uri.getScheme().toLowerCase(java.util.Locale.ROOT);
            int port=uri.getPort();
            if (("https".equals(scheme)&&port==443)||("http".equals(scheme)&&port==80)) port=-1;
            return scheme+"://"+uri.getHost().toLowerCase(java.util.Locale.ROOT)+":"+port+
                    (uri.getRawPath()==null?"":uri.getRawPath().replaceAll("/+$",""));
        }
        catch (IllegalArgumentException failure) { return raw; }
    }
    public static boolean sameResource(StorageConnection a,String from,StorageConnection b,String to) {
        String left=StoragePaths.resource(a,from),right=StoragePaths.resource(b,to);
        if (a.getId().equals(b.getId()) && left.equals(right)) return true;
        if ("LOCAL".equals(a.getProviderType()) && "LOCAL".equals(b.getProviderType())) {
            try { return Files.exists(Path.of(right)) && Files.isSameFile(Path.of(left),Path.of(right)); }
            catch (Exception failure) { throw new IllegalStateException("本地文件身份无法核对"); }
        }
        return sameRemoteConnection(a,b) && left.equals(right);
    }
}
