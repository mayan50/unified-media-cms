package com.unifiedmedia.cms.storage.spi;

import java.util.*;
import java.nio.charset.StandardCharsets;

/** Content identifiers only, never source bytes, cookies, or host entities. */
public final class HashImport {
    private HashImport() { }
    public record Request(String name,long size,String sha1,String prefixSha1,List<String> directories) {
        public Request {
            directories=List.copyOf(directories);
            var names=new ArrayList<>(directories);names.add(name);
            if(size<0||sha1==null||!sha1.matches("(?i)[0-9a-f]{40}")||prefixSha1==null||!prefixSha1.matches("(?i)[0-9a-f]{40}")
                    ||directories.size()>24||names.stream().anyMatch(n->n==null||n.isBlank()||n.getBytes(StandardCharsets.UTF_8).length>255
                    ||Set.of(".","..").contains(n)||n.contains("/")||n.contains("\\")||n.codePoints().anyMatch(Character::isISOControl)))
                throw new IllegalArgumentException("文件名、目录、大小或SHA1格式无效");
            sha1=sha1.toUpperCase(Locale.ROOT);prefixSha1=prefixSha1.toUpperCase(Locale.ROOT);
        }
    }
    public enum Status { IMPORTED,EXISTS,NEEDS_SOURCE,NOT_FOUND,CONFLICT }
    public record Result(Status status,String path) { }
    /** Results returned during a batch are provisional until verify succeeds. close never writes. */
    public interface Batch extends AutoCloseable {
        Result importByHash(Request request);
        void verify();
        @Override default void close() { }
    }
}
