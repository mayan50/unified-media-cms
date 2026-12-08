package com.unifiedmedia.cms.config;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * 唯一的项目目录解析入口，供配置默认值、兜底路由和启动器共用。
 *
 * <p>解析优先级：
 * <ol>
 *   <li>启动器注入的 {@code CMS_DATA_ROOT} 环境变量，或 {@code -Dcms.data-root} 系统属性；</li>
 *   <li>从 {@code user.dir} 逐级向上寻找带 {@code AGENTS.md} 与 {@code backend/pom.xml}
 *       的项目根（不要求 {@code data/} 已存在，新 checkout 也能识别），返回其下的 {@code data/}；</li>
 *   <li>两者都没有时直接失败：正式正文与主密钥目录不允许兜底到可回收的临时目录，
 *       必须显式配置 {@code CMS_DATA_ROOT} 后再启动。</li>
 * </ol>
 *
 * <p>本类只解析路径，不创建、不移动、不删除任何目录。
 */
public final class ProjectDataRoot {

    private ProjectDataRoot() {
    }

    public static Path resolve() {
        String configured = System.getenv("CMS_DATA_ROOT");
        if (configured == null || configured.isBlank()) {
            configured = System.getProperty("cms.data-root");
        }
        return resolve(configured);
    }

    /**
     * 使用调用方已确定的显式根（例如 Spring {@code Environment} 里来自
     * {@code --cms.data-root=/persistent/cms} 或环境变量的值），为空时再按默认规则推导。
     *
     * <p>单独提供该入口，是为了让 {@code EnvironmentPostProcessor} 不绕过 Spring 已接收的
     * 配置：JAR 脱离仓库运行时命令行参数同样合法，不能被静态解析器提前拒绝。
     */
    public static Path resolve(String configured) {
        if (configured != null && !configured.isBlank()) {
            return Path.of(configured).toAbsolutePath().normalize();
        }

        Path root = resolveProjectRoot();
        if (isProjectRoot(root)) {
            return root.resolve("data").normalize();
        }
        // 找不到稳定根时不允许启动：正文、密钥等正式数据绝不能落进可回收临时目录。
        throw new IllegalStateException(
                "无法定位项目数据根：未设置 CMS_DATA_ROOT 环境变量（或 -Dcms.data-root、--cms.data-root），"
                        + "且当前工作目录不是项目根（需要 AGENTS.md 与 backend/pom.xml）。"
                        + "请显式配置 CMS_DATA_ROOT 后再启动。");
    }

    /** 项目根（源码与 plugins 所在处），用于解析非运行数据的源码相对路径。 */
    public static Path resolveProjectRoot() {
        Path dir = Path.of(System.getProperty("user.dir")).toAbsolutePath().normalize();
        for (Path current = dir; current != null; current = current.getParent()) {
            if (isProjectRoot(current)) {
                return current;
            }
        }
        return dir;
    }

    /**
     * 项目根识别标记：AGENTS.md 与 backend/pom.xml。
     * 不要求 data/ 已存在——新 checkout 在首次写入运行数据之前也应能定位到同一个根。
     */
    static boolean isProjectRoot(Path candidate) {
        return Files.isRegularFile(candidate.resolve("AGENTS.md"))
                && Files.isRegularFile(candidate.resolve("backend/pom.xml"));
    }
}
