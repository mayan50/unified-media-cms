package com.unifiedmedia.cms.library.store;

/**
 * 资料正式位置的读写抽象。
 * <p>
 * 本地实现是真实文件 IO；受控远端实现仅在隔离测试目录中模拟远端语义
 * （离线/写失败注入），不冒充真实 115/夸克验收——后者属于工作包 B。
 */
public interface MetadataLocationStore {

    /** "local" / "controlled-remote"，证据按此口径区分真实 IO 与模拟远端。 */
    String kind();

    /** 远端离线/故障时返回 false；调用方必须转为明确的“未缓存/暂不可取”，不得伪装空资料。 */
    boolean isAvailable();

    boolean exists(String relativePath);

    byte[] read(String relativePath);

    /** 必须具备原子或失败不留半文件的语义；失败抛异常且不留可误读的残文件。 */
    void write(String relativePath, byte[] content);

    void delete(String relativePath);

    /** 列出前缀下全部文件的相对路径（'/' 分隔）；恢复扫描使用。 */
    default java.util.List<String> list(String prefix) {
        throw new UnsupportedOperationException("list not supported by " + kind());
    }

    /** 正式位置可写性探测（策略切换前的硬前置）。 */
    default void probeWritable() {
        String probe = ".umc-write-probe-" + UUID();
        byte[] payload = new byte[] {'o', 'k'};
        write(probe, payload);
        byte[] back = read(probe);
        if (back.length != 2 || back[0] != 'o' || back[1] != 'k') {
            throw new IllegalStateException("正式位置写入回读不一致");
        }
        delete(probe);
    }

    private static String UUID() { return java.util.UUID.randomUUID().toString(); }
}
