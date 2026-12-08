package com.unifiedmedia.cms.security.store;

import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import lombok.extern.slf4j.Slf4j;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.dao.DataAccessException;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Component;

import java.util.Arrays;
import java.util.List;

/**
 * 托管密钥库启动完整性校验（SEC-01B.2）— 应用正式对外可用之前验证数据库密文
 * 能否由当前主密钥解密。
 * <p>
 * Flyway 在 JPA 与 ApplicationRunner 初始化前完成 schema 迁移；本校验器随后以
 * {@code Ordered.HIGHEST_PRECEDENCE + 200} 执行。
 * 只读、幂等：不修改实体/rowVersion/nonce/ciphertext/时间字段，可重复运行。
 * <p>
 * 分支语义：
 * <ul>
 *   <li>空库 + 无 key → 允许启动，密钥库 unavailable；</li>
 *   <li>空库 + 有 key → 允许启动，不制造哨兵记录；</li>
 *   <li>非空库 + 无 key → 凭据不可用，其他功能仍可启动；</li>
 *   <li>非空库 + 正确 key → 逐条验证可认证解密（逐条清零明文），允许启动；</li>
 *   <li>非空库 + 错误 key / 损坏记录 → 标记凭据不可用，阻止新凭据写入，
 *       不自动修复/删除/重加密，也不拖垮书库与普通设置。</li>
 * </ul>
 * 日志只输出验证数量，不输出 ID/密文/nonce/AAD；异常消息固定。
 */
@Slf4j
@Component
public class ManagedSecretStartupValidator implements ApplicationRunner, Ordered {

    /** 启动校验分批大小。 */
    static final int PAGE_SIZE = 200;

    private final ManagedSecretRepository repository;
    private final SecretMasterKeyProvider masterKeyProvider;
    /** SEC-01B.3：依赖窄接口，不感知数据库实现类。 */
    private final ManagedSecretStore store;
    private final CredentialVaultState state;

    public ManagedSecretStartupValidator(ManagedSecretRepository repository,
                                         SecretMasterKeyProvider masterKeyProvider,
                                         ManagedSecretStore store) {
        this(repository,masterKeyProvider,store,new CredentialVaultState());
    }

    @org.springframework.beans.factory.annotation.Autowired
    public ManagedSecretStartupValidator(ManagedSecretRepository repository,
                                         SecretMasterKeyProvider masterKeyProvider,
                                         ManagedSecretStore store,CredentialVaultState state) {
        this.repository = repository;
        this.masterKeyProvider = masterKeyProvider;
        this.store = store;
        this.state = state;
    }

    @Override
    public int getOrder() {
        // Flyway 已在 ApplicationRunner 阶段之前完成迁移。
        return Ordered.HIGHEST_PRECEDENCE + 200;
    }

    @Override
    public void run(ApplicationArguments args) {
        final long count;
        try {
            count = repository.count();
        } catch (DataAccessException e) {
            throw new ManagedSecretStoreException("托管密钥库启动检查无法读取数据库", e);
        }

        if (count == 0) {
            state.update(masterKeyProvider.isAvailable(),0,0);
            if (masterKeyProvider.isAvailable()) {
                log.info("[ManagedSecretStartupValidator] 托管密钥库为空，主密钥已配置（暂无托管密钥）");
            } else {
                log.info("[ManagedSecretStartupValidator] 托管密钥库为空，主密钥未配置（加密能力 disabled）");
            }
            return;
        }

        // Credential failure is local: keep the app and repair/settings pages available.
        if (!masterKeyProvider.isAvailable()) {
            state.update(false,count,count);
            log.warn("[ManagedSecretStartupValidator] 主密钥不可用，凭据功能暂停；原记录保留，其他功能仍可使用");
            return;
        }

        // 逐条验证（分批读取，逐条解密、逐条清零，不把全部明文保存在集合中）
        long verified = 0;
        long unreadable = 0;
        int page = 0;
        while (true) {
            final List<ManagedSecret> batch;
            try {
                batch = repository.findAllForValidation(PageRequest.of(page, PAGE_SIZE));
            } catch (DataAccessException e) {
                throw new ManagedSecretStoreException("托管密钥库启动检查无法读取数据库", e);
            }
            if (batch.isEmpty()) break;
            for (ManagedSecret secret : batch) {
                if(!verifyOne(secret))unreadable++;
                verified++;
            }
            if (batch.size() < PAGE_SIZE) break;
            page++;
        }
        state.update(true,verified,unreadable);
        if(unreadable>0)log.warn("[ManagedSecretStartupValidator] {} 条凭据无法解密，凭据写入暂停；其他功能仍可使用",unreadable);
        else log.info("[ManagedSecretStartupValidator] 托管密钥库完整性校验通过（{} 条）", verified);
    }

    /** Maintenance may not exploit degraded startup to delete encrypted data. */
    public void requireHealthyForMaintenance() {
        run(null);
        if(!state.status().available())throw new ManagedSecretStoreException("凭据完整性校验失败，未执行回收");
    }

    public CredentialVaultState.Status status() { return state.status(); }

    /** 校验单条记录：能重建合法结构并由当前主密钥认证解密；明文 finally 中尽力清零。 */
    private boolean verifyOne(ManagedSecret secret) {
        byte[] plaintext = null;
        try {
            plaintext = store.resolve(secret.getId());
            return true;
        } catch (ManagedSecretNotFoundException e) {
            // 读到的行突然消失意味着数据被外部改动：fail closed
            return false;
        } catch (ManagedSecretStoreException e) {
            // 解密失败（篡改/AAD 不匹配/错误 key）或结构非法 → 统一固定消息，不透露是哪一条
            for(Throwable cause=e;cause!=null;cause=cause.getCause())
                if(cause instanceof DataAccessException)throw new ManagedSecretStoreException("托管密钥库启动检查无法读取数据库");
            return false;
        } finally {
            if (plaintext != null) Arrays.fill(plaintext, (byte) 0);
        }
    }
}
