package com.unifiedmedia.cms.security.store;

import com.unifiedmedia.cms.security.EncryptedSecret;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.UUID;

/**
 * 托管密钥持久化实体（SEC-01B.2）— 表 {@code managed_secrets}。
 * <p>
 * 只保存 AES-256-GCM 密文材料：<b>明文绝不是实体字段</b>；不存储原始 Base64 主密钥。
 * nonce/ciphertext 为 PostgreSQL {@code bytea}，getter/setter 防御性复制。
 * 不使用 Lombok {@code @Data}；{@code toString()} 不输出 nonce/ciphertext；
 * equals/hashCode 仅基于 UUID 身份，不依赖可变数组。
 * <p>
 * ID 必须在加密前由应用显式设置（AAD 绑定 ID），{@code @PrePersist} 只在 ID 为空时兜底，
 * 不会覆盖已显式设置的 UUID。
 */
@Entity
@Table(name = "managed_secrets")
public class ManagedSecret {

    @Id
    @Column(name = "id", nullable = false, updatable = false)
    private UUID id;

    @Column(name = "algorithm", nullable = false, length = 64)
    private String algorithm;

    @Column(name = "key_version", nullable = false)
    private Integer keyVersion;

    @Column(name = "nonce", nullable = false, columnDefinition = "bytea")
    private byte[] nonce;

    @Column(name = "ciphertext", nullable = false, columnDefinition = "bytea")
    private byte[] ciphertext;

    @Version
    @Column(name = "row_version", nullable = false)
    private Long rowVersion;

    @Column(name = "created_at", nullable = false, updatable = false)
    private LocalDateTime createdAt;

    @Column(name = "updated_at")
    private LocalDateTime updatedAt;

    protected ManagedSecret() {
        // JPA
    }

    /**
     * 从加密结果创建实体。ID 必须由调用方在加密前生成（AAD 绑定）。
     *
     * @throws IllegalArgumentException 输入非法（复用 EncryptedSecret 的校验语义）
     */
    public ManagedSecret(UUID id, EncryptedSecret encrypted) {
        if (id == null) {
            throw new IllegalArgumentException("托管密钥记录需要显式 ID（AAD 绑定）");
        }
        this.id = id;
        this.algorithm = encrypted.getAlgorithm();
        this.keyVersion = encrypted.getKeyVersion();
        this.nonce = encrypted.getNonce();
        this.ciphertext = encrypted.getCiphertext();
    }

    /** 从持久化行重建加密结果（复用 EncryptedSecret 的结构校验拒绝畸形数据）。 */
    public EncryptedSecret toEncryptedSecret() {
        return new EncryptedSecret(algorithm, keyVersion, nonce, ciphertext);
    }

    @PrePersist
    void prePersist() {
        // 只兜底，不覆盖显式设置的 ID（AAD 绑定要求）
        if (id == null) id = UUID.randomUUID();
        if (createdAt == null) createdAt = LocalDateTime.now();
        if (updatedAt == null) updatedAt = createdAt;
    }

    @PreUpdate
    void preUpdate() {
        updatedAt = LocalDateTime.now();
    }

    // ---- 访问器 ----

    public UUID getId() {
        return id;
    }

    public String getAlgorithm() {
        return algorithm;
    }

    public Integer getKeyVersion() {
        return keyVersion;
    }

    /** 防御性复制。 */
    public byte[] getNonce() {
        return nonce == null ? null : Arrays.copyOf(nonce, nonce.length);
    }

    /** 防御性复制。 */
    public byte[] getCiphertext() {
        return ciphertext == null ? null : Arrays.copyOf(ciphertext, ciphertext.length);
    }

    public Long getRowVersion() {
        return rowVersion;
    }

    public LocalDateTime getCreatedAt() {
        return createdAt;
    }

    public LocalDateTime getUpdatedAt() {
        return updatedAt;
    }

    /** 只用于替换场景内部覆盖（nonce/ciphertext 均来自当前加密结果）。 */
    void applyReplacement(EncryptedSecret encrypted) {
        this.algorithm = encrypted.getAlgorithm();
        this.keyVersion = encrypted.getKeyVersion();
        this.nonce = encrypted.getNonce();
        this.ciphertext = encrypted.getCiphertext();
    }

    @Override
    public String toString() {
        return "ManagedSecret{id=" + id + ", algorithm=" + algorithm
                + ", keyVersion=" + keyVersion + ", rowVersion=" + rowVersion
                + ", nonce=***, ciphertext=***}";
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ManagedSecret that)) return false;
        return id != null && id.equals(that.id);
    }

    @Override
    public int hashCode() {
        return id != null ? id.hashCode() : 0;
    }
}
