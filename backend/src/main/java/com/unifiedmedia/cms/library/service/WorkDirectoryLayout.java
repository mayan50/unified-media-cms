package com.unifiedmedia.cms.library.service;

import com.unifiedmedia.cms.library.manifest.CollectionManifest;

import java.util.Locale;

/**
 * Emby 风格三层伴生作品目录布局：原文件、封面与三层伴生（{@code work.json} + 可选 {@code group.json} + {@code <文件主名>.json}）
 * 同置于作品目录内，替代旧 {@code .umc} 隐藏目录与 {@code book.manifest.json}。
 * 支持普通单本、同目录多版本（按文件主名绑定独立 {@code <stem>.json}）与多卷作品（共用作品目录，保留卷/季坐标）。
 */
public final class WorkDirectoryLayout {

    public static final String WORK_SIDECAR = "work.json";
    public static final String GROUP_SIDECAR = "group.json";

    private WorkDirectoryLayout() {}

    /** 作品根伴生文件路径：<workDir>/work.json（位于根目录时直接返回 work.json）。 */
    public static String workSidecarPath(String workDir) {
        return join(workDir, WORK_SIDECAR);
    }

    /** 媒体文件同名伴生文件路径：<dir>/<完整文件名>.json（如 三体.txt.json / 三体.epub.json，避免同名不同格式撞车）。 */
    public static String itemSidecarPath(String rootRelativeMediaPath) {
        return normalizedPath(rootRelativeMediaPath) + ".json";
    }

    /** 扫描 PDF 的伴生 OCR 文本文件路径：<dir>/<完整文件名>.ocr.txt（如 轻舔丝绒.pdf.ocr.txt）。 */
    public static String ocrCompanionPath(String rootRelativeMediaPath) {
        return normalizedPath(rootRelativeMediaPath) + ".ocr.txt";
    }

    /** 分组目录伴生文件路径：<groupDir>/group.json。 */
    public static String groupSidecarPath(String groupDir) {
        return join(groupDir, GROUP_SIDECAR);
    }

    /** 作品目录内的主封面路径：<workDir>/cover.<ext>。 */
    public static String workCoverPath(String workDir, String ext) {
        String cleanExt = (ext == null || ext.isBlank() || ext.length() > 8)
                ? "jpg" : ext.replaceAll("[^a-zA-Z0-9]", "").toLowerCase(Locale.ROOT);
        if (cleanExt.isBlank()) cleanExt = "jpg";
        return join(workDir, "cover." + cleanExt);
    }

    /** 剥离目录前缀，仅保留纯文件名。 */
    public static String fileNameOf(String path) {
        if (path == null || path.isBlank()) return null;
        String normalized = path.replace('\\', '/').replaceAll("^/+|/+$", "");
        int slash = normalized.lastIndexOf('/');
        return slash < 0 ? normalized : normalized.substring(slash + 1);
    }

    private static String normalizedPath(String path) {
        return path.replace('\\', '/').replaceAll("^/+", "");
    }

    /** 从库根相对媒体路径推导作品目录相对路径（不含首尾斜杠；位于根目录时返回空串）。 */
    public static String workDirOf(String rootRelativeMediaPath) {
        if (rootRelativeMediaPath == null || rootRelativeMediaPath.isBlank()) return "";
        String normalized = rootRelativeMediaPath.replace('\\', '/').replaceAll("^/+|/+$", "");
        int slash = normalized.lastIndexOf('/');
        return slash <= 0 ? "" : normalized.substring(0, slash);
    }

    /** 从清单所有媒体文件中取第一个非空路径推导作品目录。 */
    public static String workDirOf(CollectionManifest manifest) {
        if (manifest == null) return "";
        if (manifest.entries() != null) {
            for (var entry : manifest.entries()) {
                if (entry.files() != null) {
                    for (var file : entry.files()) {
                        if (file.rootRelativePath() != null && !file.rootRelativePath().isBlank()) {
                            return workDirOf(file.rootRelativePath());
                        }
                    }
                }
            }
        }
        if (manifest.groupFiles() != null) {
            for (var file : manifest.groupFiles()) {
                if (file.rootRelativePath() != null && !file.rootRelativePath().isBlank()) {
                    return workDirOf(file.rootRelativePath());
                }
            }
        }
        return "";
    }

    /** 判断路径是否为作品目录内的作品级伴生入口（仅认 {@code work.json}）。 */
    public static boolean isWorkManifest(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) return false;
        String normalized = relativePath.replace('\\', '/').replaceAll("^/+", "");
        if (normalized.startsWith(".umc/") || normalized.contains("/.umc/")) return false;
        return WORK_SIDECAR.equals(fileNameOf(normalized));
    }

    /** 判断路径是否为作品目录内的随作品附属文件（三层伴生 JSON、普通 NFO、OCR 文本或封面），扫描时不计入正文媒体文件。 */
    public static boolean isWorkSidecar(String relativePath) {
        if (relativePath == null || relativePath.isBlank()) return false;
        String normalized = relativePath.replace('\\', '/').replaceAll("^/+", "");
        if (normalized.startsWith(".umc/") || normalized.contains("/.umc/")) return true;
        if (isWorkManifest(normalized)) return true;
        String fileName = fileNameOf(normalized).toLowerCase(Locale.ROOT);
        if (GROUP_SIDECAR.equals(fileName) || fileName.endsWith(".json")
                || fileName.endsWith(".nfo") || fileName.endsWith(".ocr.txt")) return true;
        return fileName.matches("^(?:.+\\.)?cover(?:\\.[0-9a-f]{8})?\\.[a-z0-9]{1,8}$");
    }

    private static String join(String dir, String file) {
        if (dir == null || dir.isBlank()) return file;
        return dir.replaceAll("/+$", "") + "/" + file;
    }
}
