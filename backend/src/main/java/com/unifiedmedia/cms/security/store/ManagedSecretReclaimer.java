package com.unifiedmedia.cms.security.store;

import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;

/** Internal maintenance only: no arbitrary-delete HTTP API and no timer until activation policy is settled. */
@Service @RequiredArgsConstructor
public class ManagedSecretReclaimer {
    private final JdbcTemplate jdbc;
    private final ManagedSecretReferences references;
    private final SecretMasterKeyProvider masterKey;
    private final ManagedSecretStartupValidator integrity;
    public enum Outcome { REMOVED, RETAINED, ABSENT }

    @Transactional
    public Outcome reclaim(UUID id) {
        if(id==null) throw new ManagedSecretStoreException("密钥回收需要合法候选身份");
        try {
            if(jdbc.queryForList("SELECT id FROM managed_secrets WHERE id=? FOR UPDATE",UUID.class,id).isEmpty()) return Outcome.ABSENT;
            if(!masterKey.isAvailable()) throw new ManagedSecretStoreException("主密钥不可用，未执行回收");
            if(!references.writeProtectionComplete()) throw new ManagedSecretStoreException("密钥引用保护不完整，未执行回收");
            // The exclusive row lock serializes reference writes and same-ID replacement.
            if(references.inspect().ids().contains(id)) return Outcome.RETAINED;
            // Do not use reclamation to make an invalid key/corrupt store pass its startup guard.
            integrity.requireHealthyForMaintenance();
            if(jdbc.update("DELETE FROM managed_secrets WHERE id=?",id)!=1)
                throw new ManagedSecretStoreException("密钥回收未完成");
            return Outcome.REMOVED;
        } catch(ManagedSecretStoreException safe) {throw safe;}
        catch(RuntimeException failure) {throw new ManagedSecretStoreException("密钥回收未完成，原记录已保留");}
    }
}
