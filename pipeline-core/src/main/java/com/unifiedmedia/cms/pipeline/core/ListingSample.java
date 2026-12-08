package com.unifiedmedia.cms.pipeline.core;

import java.util.List;

/**
 * 采样列举结果：条目 + 如实已知的目录规模。
 *
 * <p>规模报告的规范（对齐"能便宜拿到就报准数，绝不为了凑数追加请求"）：</p>
 * <ul>
 *   <li>协议免费附带总数（如 115/夸克列表第一页的 count、本地一次遍历、WebDAV 单次 PROPFIND）→ 报 {@link #exactCount()}；</li>
 *   <li>协议只给分页、没有总数（如 S3 满页 1000）→ 报 {@link #atLeast()} 下限，界面显示"1000+"这类诚实下界；</li>
 *   <li>两者至少报其一；禁止为凑准数多打任何请求。</li>
 * </ul>
 */
public record ListingSample(List<VfsFile> entries, Long exactCount, Long atLeast, boolean truncated) {
    public ListingSample {
        entries = entries == null ? List.of() : List.copyOf(entries);
        if (exactCount == null && atLeast == null) throw new IllegalArgumentException("列举结果必须报告已知规模（准数或下限）");
        if (exactCount != null && (exactCount < 0 || exactCount < entries.size()))
            throw new IllegalArgumentException("列举准数不能小于已返回条目数");
        if (atLeast != null && atLeast < entries.size())
            throw new IllegalArgumentException("列举下限不能小于已返回条目数");
    }

    /** 完整列举（-1 语义）的便捷构造：条目即全部，准数即条目数。 */
    public static ListingSample complete(List<VfsFile> entries) {
        return new ListingSample(entries, (long) entries.size(), null, false);
    }
}
