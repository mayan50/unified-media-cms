package com.unifiedmedia.cms.pipeline.core;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * 存储适配器 SPI — 虚拟文件系统的核心抽象。
 * <p>
 * 所有存储类型必须实现此接口，底座通过 {@code StorageAdapterRegistry} 自动发现。
 * 本地文件实现零拷贝优化，远端存储按需拉取。
 */
public interface StorageAdapter {

    default boolean supportsHashImport() { return false; }
    default boolean supportsHashImportBatch() { return false; }
    default com.unifiedmedia.cms.storage.spi.HashImport.Batch openHashImportBatch(StorageConnection node,String directory) {
        throw new UnsupportedOperationException("该存储不支持批量加速");
    }
    default com.unifiedmedia.cms.storage.spi.HashImport.Result importByHash(StorageConnection node,String directory,com.unifiedmedia.cms.storage.spi.HashImport.Request request) {
        throw new UnsupportedOperationException("该存储不支持哈希导入");
    }

    /** 支持的存储类型，如 "LOCAL"、"S3"、"WEBDAV" */
    String supports();

    /**
     * {@link #downloadToSandbox} 是否直接返回原始本地文件路径（零拷贝、无需调用方释放临时文件）。
     * 本地磁盘或直连挂载存储返回 {@code true}；远端下载到沙箱的存储返回 {@code false}。
     */
    default boolean isLocalZeroCopy() { return false; }

    /**
     * 读写调度是否需要纳入远端并发/限流额度闸门。
     * 默认非零拷贝存储均需要远端额度控制；本地直连存储不受远端闸门约束。
     */
    default boolean requiresRemoteQuota() { return !isLocalZeroCopy(); }

    /**
     * Applies committed request-limit settings to this provider's running queues.
     * An in-process notification. It does not read credentials or contact remote storage.
     */
    default void applyRequestRateLimit(StorageConnection node) { }

    /**
     * 目录路径是否为云盘/远端抽象定位（需要通过面包屑解析展示名、受云盘大目录保护等）。
     * 本地与直连协议（如 WebDAV）返回 {@code false}；云盘插件默认返回 {@code true}。
     */
    default boolean isCloudStorage() { return !isLocalZeroCopy(); }

    /** 自动监听/轮询触发能力声明，供前端与任务配置展示，避免宿主按 providerType 硬编码分支。 */
    record WatchCapabilities(
            List<String> supportedWatchModes,
            int defaultIntervalSeconds,
            int minIntervalSeconds,
            String recommendation,
            boolean webhookSupported,
            String webhookDocUrl) {
        public WatchCapabilities {
            supportedWatchModes = supportedWatchModes == null ? List.of("POLL") : List.copyOf(supportedWatchModes);
        }
    }

    /** 该存储的目录变更监听与轮询建议能力。 */
    default WatchCapabilities watchCapabilities() {
        return new WatchCapabilities(
                List.of("POLL"),
                300,
                60,
                "默认使用轮询模式。",
                false,
                null);
    }

    /**
     * 写入侧稳定资源身份（FIX-01 三段）：同一账号／凭据下的多个节点共用同一份
     * 写入额度——如两个 115 节点挂同一账号时返回 {@code "CLOUD115:<账号ID>"}。
     * 只读连接配置、零网络 IO；返回 null 表示该存储无共享身份（按节点自身计量）。
     * 调度闸门在锁外调用，识别身份不等于识别厂商：任何键对调度器都不透明。
     */
    default String writeQuotaIdentity(StorageConnection node) { return null; }

    /**
     * 读取侧稳定资源身份：同账号下载互斥计量（受阻的远端下载留在队列，
     * 不占用读取线程，本地／其他账号读取照常）。返回 null 表示按节点自身计量。
     */
    default String readQuotaIdentity(StorageConnection node) { return null; }

    /**
     * 该写入身份此刻是否接受新写入（账号限频冷却中为 false）：件留在队列等待，
     * 不失败、不占线程空转，冷却解除后由后续归还／提交触发的重扫描放行。
     * 实现必须廉价且无网络 IO（只读本进程内状态）。
     */
    default boolean writeAdmissible(StorageConnection node) { return true; }

    /**
     * 写入受阻的自行解除时刻（FIX-01 复核二轮）：账号限频冷却的截止时刻；
     * 返回 null 表示当前受阻条件<b>不会</b>自行解除（如纯额度占用，归还即触发重扫描），
     * 闸门不必安排定时唤醒。 {@link #writeAdmissible} 为 true 时无需调用。
     * 实现必须廉价且无网络 IO（只读本进程内状态）。
     */
    default java.time.Instant writeBlockedUntil(StorageConnection node) { return null; }

    /** Real directory event support, distinct from periodic remote listing. Opt in only with a watchable path. */
    default boolean supportsDirectoryWatch() { return false; }
    default Path directoryWatchPath(StorageConnection node,String path) {
        throw new UnsupportedOperationException("Directory events are not supported");
    }

    /**
     * 判断是否可以处理指定 providerType。
     * 默认只匹配 supports()，子类可覆盖以支持多种类型（如 S3 适配器同时处理 MINIO）。
     */
    default boolean canHandle(String providerType) {
        return supports().equalsIgnoreCase(providerType);
    }

    /**
     * 核心列举方法：列出目录内容，最多返回 {@code maxEntries} 条，并如实报告目录规模。
     *
     * <p>规范（新增存储实现时必须遵守）：</p>
     * <ul>
     *   <li>{@code maxEntries == -1} 表示完整列举：不截断、不许提前停，{@code exactCount} 必须是全目录真实总数；</li>
     *   <li>{@code maxEntries > 0} 表示采样列举：目录总数不超过该值时应完整返回；超过时可以只返回一个便宜的
     *       前缀样本（如协议第一页），并如实置 {@code truncated=true}；</li>
     *   <li>规模"能免费拿到就报准数"（如 115/夸克列表第一页自带的 count、本地一次遍历、WebDAV 单次 PROPFIND）；
     *       免费拿不到就报下限（如 S3 只知道满页 1000 → {@code atLeast=1000}，界面显示"1000+"）；
     *       <b>绝不为凑准数追加任何额外请求</b>；</li>
     *   <li>绝不为目录规模抛"目录过大"类异常——采样语义下大目录是正常情况，截断并报数即可；
     *       需要按预算拒绝时由宿主层统一判断。</li>
     * </ul>
     */
    ListingSample listFiles(StorageConnection node, String targetPath, long maxEntries);

    /** 兼容入口：完整列举，等价于 {@code listFiles(node, targetPath, -1)} 的条目部分。 */
    default List<VfsFile> listFiles(StorageConnection node, String targetPath) {
        return listFiles(node, targetPath, -1L).entries();
    }
    /** Explicit user refresh invalidates metadata, but must not bypass account rate limits. */
    default void refreshDirectory(StorageConnection node,String path) { }
    /** Display names are separate from stable locators. Empty means the path itself uses names. */
    record DirectoryBreadcrumb(String path,String name) {
        public DirectoryBreadcrumb { java.util.Objects.requireNonNull(path);java.util.Objects.requireNonNull(name); }
    }
    default List<DirectoryBreadcrumb> directoryBreadcrumbs(StorageConnection node,String path) { return List.of(); }

    /** 将远端文件拉取到本地沙箱，返回本地路径。本地文件直接返回原始路径（零拷贝） */
    Path downloadToSandbox(StorageConnection node, VfsFile file, String taskId);

    /**
     * 受限整件下载（FIX-01 复核六轮组2）：供整理暂存预算下的固化输入专用。
     * 契约：
     * <ul>
     *   <li><b>写入前按实际写入量原子取得共享暂存额度</b>：调用 {@code reserveBytes.test(totalBytes)}
     *       （累计总字节；单纯读取一次剩余额度不得作为预留）。已知真实大小可提前预留，
     *       未知或流中变化的大小须在继续写入前核对；取不到额度即拒绝
     *       （{@code com.unifiedmedia.cms.storage.spi.StorageProviderException} 的
     *       {@code FILE_TOO_LARGE}），不得先落盘超限字节再拒绝；</li>
     *   <li><b>恰一份落盘</b>：直接写入临时服务登记管理的暂存文件（不经文件
     *       缓存底本——「底本＋借出」两份重叠即超预算），固化方校验后直接钉住；</li>
     *   <li><b>取消与失败即清理</b>（含部分写入）：写入前后与流中核对 {@code cancellation}；
     *       清理未完全成功（releaseFile 上报 incomplete）时把暂存路径经 {@code cleanupDebtSink}
     *       交回宿主登记欠账（路径仍登记在临时服务、清理重试可回收），再抛原始失败。</li>
     * </ul>
     * 默认退化为无界整件下载（{@link #downloadToSandbox}）——沿用默认的适配器
     * （如 S3、夸克等）仍按无界路径（峰值＝底本＋借出或落盘后核验）记为未通过项，单独记录。
     */
    default Path downloadExclusive(StorageConnection node, VfsFile file, String taskId,
            java.util.function.LongPredicate reserveBytes,
            java.util.function.Consumer<Path> cleanupDebtSink,
            Runnable cancellation) {
        return downloadToSandbox(node, file, taskId);
    }

    /** 便捷重载：无外部取消检查时委派 6 参受限整件下载。 */
    default Path downloadExclusive(StorageConnection node, VfsFile file, String taskId,
            java.util.function.LongPredicate reserveBytes,
            java.util.function.Consumer<Path> cleanupDebtSink) {
        return downloadExclusive(node, file, taskId, reserveBytes, cleanupDebtSink, () -> {});
    }

    /** 将本地沙箱文件推送到远端存储 */
    void uploadFromSandbox(StorageConnection node, Path localSandboxFile, String targetRemotePath);

    /** Publication may assign a new opaque ID; callers persist this returned locator. */
    default String publishFromSandbox(StorageConnection node, Path file, String targetPath) {
        uploadFromSandbox(node,file,targetPath);
        return targetPath;
    }
    /** Resolve an existing alias before ownership checks; new destinations remain unchanged. */
    /** A stable remote ID may disappear; the stored display name permits restoring its replacement. */
    default String publishFromSandbox(StorageConnection node,Path file,String targetPath,String fileName) {
        return publishFromSandbox(node,file,targetPath);
    }

    /**
     * Publish and report an authoritative target locator as soon as it is available.
     * The observer must run synchronously and must never receive an unverified name alias.
     */
    default String publishWithLocator(StorageConnection node, Path file, String targetPath,
                                      java.util.function.Consumer<String> identified) {
        String locator = publishFromSandbox(node, file, targetPath);
        identified.accept(locator);
        return locator;
    }

    /**
     * 提供方侧实时核对（2026-11-23 修复轮）：确认该地址所指<b>确切对象</b>的当前内容
     * 是否与 {@code sameInput} 这同一份输入完全一致。凭据必须来自对该对象的实时校验
     * 接口（如按文件 ID 的 get_info），并核对对象身份、大小与同一份输入的摘要；
     * 绝不能以调用方输入的缓存冒充实时凭据，也绝不携带 URL/Cookie/原始报文。
     * <p>返回空表示该提供方无法在不全量回读的情况下核对——调用方必须保留现有全量
     * 回读校验，不得因此放松校验。</p>
     * <p>返回 false 表示核对不一致（目标上是别的内容），调用方走既有冲突判定。</p>
     */
    default java.util.Optional<Boolean> verifyContent(StorageConnection node, String address, java.nio.file.Path sameInput) {
        return java.util.Optional.empty();
    }

    /**
     * 目标现存文件的低成本元信息与内容核对结果（不下载整件）。
     *
     * @param size           目标文件字节数；未知时为 {@code -1}
     * @param lastModified   目标文件最后修改时间；未知时为 {@code null}
     * @param contentMatches {@code true} 表示提供方在不下载整件的情况下确认内容完全一致；
     *                       {@code false} 表示确认内容不同；{@code null} 表示无法低成本核对内容
     * @param objectIdentity 目标对象的规范身份定位器（如 115 的 {@code /20/<fileId>}），用于人工确认后核对仍为同一对象；未知时可为 {@code null}
     */
    record ExistingTargetInfo(long size, java.time.Instant lastModified, Boolean contentMatches, String objectIdentity) {
        public ExistingTargetInfo(long size, java.time.Instant lastModified, Boolean contentMatches) {
            this(size, lastModified, contentMatches, null);
        }
    }

    /**
     * 低成本检查目标路径已存在文件的大小、修改时间及内容是否与 {@code sameInput} 一致。
     * <b>严禁为了对比内容而全量下载远端文件</b>：不支持低成本摘要核对的提供方返回 {@code contentMatches=null}
     * 或直接沿用默认 {@link java.util.Optional#empty()}，由宿主按冲突策略或询问用户处理。
     */
    default java.util.Optional<ExistingTargetInfo> inspectExistingTarget(
            StorageConnection node, String address, Path sameInput) {
        return java.util.Optional.empty();
    }

    /**
     * 带本次发布尝试令牌的上传（2026-11-27 修复轮）：提供方可用 {@code attemptToken} 隔离并标记本次上传，
     * 使回执丢失后的跨重试对账只认领“确属本次尝试”的对象，不凭时间窗口认领他人写入的同名同内容文件。
     * 默认退化为 {@link #publishWithLocator}。
     */
    default String publishWithAttemptToken(
            StorageConnection node, Path file, String address, String attemptToken,
            java.util.function.Consumer<String> identified) {
        return publishWithLocator(node, file, address, identified);
    }

    /**
     * 中断上传后的因果对账：
     * <ul>
     *   <li>若已有落库的 {@code confirmedLocator}（对象 ID 已保存，改名或登记中断），优先按该对象 ID 核对目录、
     *       身份与内容，未改名则继续改名，已改名则直接返回；</li>
     *   <li>若尚未保存对象 ID，仅认领携带本次 {@code attemptToken} 标记且大小/摘要一致的暂存对象，
     *       找回后先通过 {@code identified} 落库对象 ID 再改名；</li>
     *   <li>若最终文件名已被其他对象占用，保留双方文件并抛出冲突异常；绝不凭时间窗口认领他人写入。</li>
     * </ul>
     */
    default java.util.Optional<String> reconcileInterruptedUpload(
            StorageConnection node, String plannedDestination, Path sameInput,
            String attemptToken, String confirmedLocator,
            java.util.function.Consumer<String> identified) {
        return java.util.Optional.empty();
    }

    default String canonicalPath(StorageConnection node,String path) { return path; }

    /**
     * 在指定路径创建目录（幂等：已存在视为成功）。目录浏览器「新建文件夹」用，
     * 语义与写入时自动建目录解耦——用户显式创建，绝不静默发生。
     * 未实现（如暂未接入建目录 API 的云盘插件）时抛 UnsupportedOperationException，调用方如实提示。
     */
    default void createDirectory(StorageConnection node, String path) {
        throw new UnsupportedOperationException("createDirectory not supported by " + supports());
    }

    /** 删除远端文件（可选） */
    default void delete(StorageConnection node, String remotePath) {
        throw new UnsupportedOperationException("delete not supported by " + supports());
    }

    /** 重命名远端文件（可选） */
    default void rename(StorageConnection node, String oldPath, String newName) {
        throw new UnsupportedOperationException("rename not supported by " + supports());
    }

    /** Explicit source-file operations must never reuse overwrite-capable publication methods. */
    record SourceRevision(String identity) {
        public SourceRevision { if(identity==null||identity.isBlank())throw new IllegalArgumentException("文件身份不可核对"); }
        @Override public String toString(){return "SourceRevision{identity=***}";}
    }
    default boolean supportsSourceMutation() { return false; }
    default SourceRevision sourceRevision(StorageConnection node,String path) {
        throw new UnsupportedOperationException("当前存储不支持安全的原件操作");
    }
    default void deleteSource(StorageConnection node,String path,SourceRevision expected) {
        throw new UnsupportedOperationException("当前存储不支持安全的原件操作");
    }

    /** An immutable directory identity when this adapter can recheck it before empty-directory removal. */
    default Optional<String> emptyDirectoryIdentity(StorageConnection node, String path) { return Optional.empty(); }

    /** True when removed or already absent. False when the directory changed or contains entries. */
    default boolean deleteEmptyDirectory(StorageConnection node, String path, String expectedIdentity) {
        return false;
    }

    default void renameSource(StorageConnection node,String path,String destination,SourceRevision expected) {
        throw new UnsupportedOperationException("当前存储不支持安全的原件操作");
    }

    /** Version-aware mutations must reject changed sources and must never overwrite a rename target. */
    default String renameSourceAndGetPath(StorageConnection node,String path,String destination,SourceRevision expected) {
        renameSource(node,path,destination,expected);
        return canonicalPath(node,destination);
    }

    /** 复制文件到新路径（可选）— LOCAL=Files.copy, S3=CopyObject, WebDAV=COPY */
    default void copyTo(StorageConnection node, String sourcePath, String targetPath) {
        throw new UnsupportedOperationException("copyTo not supported by " + supports());
    }

    /** 创建硬链接（可选）— 仅 LOCAL 支持，同文件系统零额外空间 */
    default void hardlink(StorageConnection node, String sourcePath, String targetPath) {
        throw new UnsupportedOperationException("hardlink not supported by " + supports());
    }

    /** 创建软链接（可选）— 仅 LOCAL 支持，跨文件系统零额外空间 */
    default void symlink(StorageConnection node, String sourcePath, String targetPath) {
        throw new UnsupportedOperationException("symlink not supported by " + supports());
    }

    /**
     * 获取存储节点的容量指标。
     * 本地存储：FileStore.getTotalSpace/getUsableSpace（毫秒级，零 DB I/O）
     * 远端存储：Admin API 或 ListObjects 累加
     * <p>
     * 严禁将返回值持久化到数据库——容量是易变数据，真相源是文件系统。
     */
    default StorageMetrics getStorageMetrics(StorageConnection node) {
        throw new UnsupportedOperationException("getStorageMetrics not supported by " + supports());
    }

    /** 容量检查以实际工作目录为准；远端默认沿用服务/桶级容量。 */
    default StorageMetrics getStorageMetrics(StorageConnection node, String directory) {
        return getStorageMetrics(node);
    }

    /**
     * 检查指定资源路径的文件是否存在于存储节点上。
     * LOCAL: Files.exists()
     * S3/MinIO: HeadObject
     * WebDAV: PROPFIND
     */
    default boolean exists(StorageConnection node, String relativePath) {
        throw new UnsupportedOperationException("exists not supported by " + supports());
    }

    /**
     * 批量检查文件是否存在，返回不存在的文件路径列表。
     * 默认实现逐个调用 exists()，子类可覆盖为批量 API 以提升性能。
     * <p>
     * 用途：对明确的资源地址进行批量存在性检查。
     *
     * @param node          存储节点
     * @param relativePaths 待检查的相对路径列表
     * @return 不存在的文件路径列表（空列表表示全部存在）
     */
    default List<String> batchExists(StorageConnection node, List<String> relativePaths) {
        List<String> missing = new ArrayList<>();
        for (String path : relativePaths) {
            if (!exists(node, path)) {
                missing.add(path);
            }
        }
        return missing;
    }

    /**
     * 测试存储节点连通性。
     * <p>
     * 返回 ConnectionTestResult 包含是否成功、失败原因、以及可选的额外信息（如桶是否已存在）。
     * 各适配器必须实现此方法以支持前端"测试连接"按钮。
     */
    default ConnectionTestResult testConnection(StorageConnection node) {
        throw new UnsupportedOperationException("testConnection not supported by " + supports());
    }

    /**
     * 确保存储桶/目录存在（如 MinIO 自动创建桶）。
     * <p>
     * 仅 S3/MinIO 适配器需要实现。其他类型默认无操作。
     *
     * @return true 如果桶被新创建，false 如果桶已存在
     */
    default boolean ensureBucket(StorageConnection node) {
        return false; // 默认无操作
    }

}
