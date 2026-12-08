package com.unifiedmedia.cms.security.store;

import com.unifiedmedia.cms.pipeline.core.SecretRef;

import java.util.UUID;

/**
 * 内部托管密钥库窄接口（SEC-01B.2）。
 * <p>
 * 数据流：调用方明文字节 → {@code SecretCipher}(AES-256-GCM) → PostgreSQL
 * {@code managed_secrets} → 返回 {@code {"$secretRef":"managed:<uuid>"}}。
 * <p>
 * 语义约束：
 * <ul>
 *   <li>{@link #create(byte[])} 返回 managed: 结构化 {@link SecretRef}；</li>
 *   <li>{@link #resolve(UUID)} 返回<b>新分配</b>的明文字节数组，<b>调用方负责使用后清零</b>；</li>
 *   <li>{@link #replace(UUID, byte[])} 保持 UUID 不变、重新生成 nonce，已有引用继续有效；</li>
 *   <li>{@link #exists(UUID)} 不解密；</li>
 *   <li>不提供返回实体/密文详情/明文列表或任意删除的公共方法
 *       （任意删除会制造悬空引用；无引用回收由独立受控维护服务处理）。</li>
 * </ul>
 */
public interface ManagedSecretStore {

    /**
     * 加密并保存明文，返回 managed: 引用。
     *
     * @throws IllegalArgumentException 明文 null/空/超限
     * @throws ManagedSecretStoreException 主密钥不可用或持久化失败
     */
    SecretRef create(byte[] plaintext);

    /**
     * 解密并返回明文。<b>返回值是新分配的字节数组，调用方负责使用后清零</b>
     * （Java 无法保证自动擦除，best effort）。
     *
     * @throws ManagedSecretNotFoundException ID 不存在
     * @throws ManagedSecretStoreException 数据损坏/篡改/主密钥不匹配/结构非法
     */
    byte[] resolve(UUID id);

    /**
     * 原地替换明文：UUID 不变、nonce 重新生成、rowVersion 递增，旧引用继续有效。
     *
     * @throws ManagedSecretNotFoundException ID 不存在
     * @throws ManagedSecretStoreException 输入非法/主密钥不可用/持久化失败
     */
    void replace(UUID id, byte[] plaintext);

    /** 引用是否存在（不解密）。 */
    boolean exists(UUID id);
}
