package com.unifiedmedia.cms.content;

/** A safe, typed resource result. No provider exception, address or body is exposed. */
public final class ContentResourceException extends IllegalStateException {
    public enum State { AVAILABLE, MISSING, CORRUPT, UNAVAILABLE }
    private final State state;

    public ContentResourceException(State state) {
        super(switch (state) {
            case MISSING -> "正式正文文件缺失，可重新输入匹配来源以修复";
            case CORRUPT -> "正式正文完整性校验失败";
            case UNAVAILABLE -> "正文存储暂时不可访问，请检查连接与权限后重试";
            case AVAILABLE -> "正文资源状态无效";
        });
        this.state = state;
    }

    public State state() { return state; }
}
