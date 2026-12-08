package com.unifiedmedia.cms.security.store;

import com.unifiedmedia.cms.pipeline.core.SecretRef;

import java.util.UUID;

/**
 * 托管密钥 AAD 生成工具（SEC-01B.2）— 单一来源，禁止在各处拼接字符串模板。
 * <p>
 * 固定语义：{@code managed-secret:<uuid>:v<keyVersion>}，UTF-8 编码。
 * ID 使用 UUID 标准小写字符串表示；keyVersion 必须与记录字段一致。
 * AAD 不持久化，由 ID 和 keyVersion 确定性生成。
 * 本工具不输出密钥或明文。
 */
public final class ManagedSecretAad {

    private ManagedSecretAad() {}

    /**
     * 生成绑定托管密钥记录的 AAD 字节。
     *
     * @param id         托管密钥记录 ID（null 视为非法输入）
     * @param keyVersion 记录 keyVersion（必须为正数）
     * @return UTF-8 编码的 AAD 字节（新数组，调用方可自由修改）
     * @throws IllegalArgumentException 输入非法
     */
    public static byte[] forRecord(UUID id, int keyVersion) {
        if (id == null) {
            throw new IllegalArgumentException("托管密钥 AAD 生成需要非空 ID");
        }
        if (keyVersion <= 0) {
            throw new IllegalArgumentException("托管密钥 AAD 生成需要正数 keyVersion");
        }
        String aad = "managed-secret:" + id.toString().toLowerCase(java.util.Locale.ROOT)
                + ":v" + keyVersion;
        return aad.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** 与 {@link SecretRef} 值共享的引用语义：返回 managed: 前缀引用标识。 */
    public static String refValue(UUID id) {
        if (id == null) {
            throw new IllegalArgumentException("托管密钥引用生成需要非空 ID");
        }
        return "managed:" + id.toString().toLowerCase(java.util.Locale.ROOT);
    }
}