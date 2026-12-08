package com.unifiedmedia.cms.security.resolve;

/**
 * 单个敏感字段的更新请求。
 *
 * @param action KEEP / REPLACE / CLEAR
 * @param value  仅 REPLACE 时允许且必填的临时明文
 */
public record SecretFieldUpdate(SecretUpdateAction action, String value) {
    public static SecretFieldUpdate keep() {
        return new SecretFieldUpdate(SecretUpdateAction.KEEP, null);
    }

    @Override
    public String toString() {
        return "SecretFieldUpdate[action=" + action + ", value=***]";
    }
}
