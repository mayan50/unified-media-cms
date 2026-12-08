package com.unifiedmedia.cms.security.store;

import com.unifiedmedia.cms.auth.AuthUserRepository;
import com.unifiedmedia.cms.security.FileSecretMasterKeyProvider;
import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import lombok.RequiredArgsConstructor;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.stereotype.Component;

/** Runs after database migrations, before credential integrity validation. */
@Component @RequiredArgsConstructor
public class LocalMasterKeyInitializer implements ApplicationRunner,Ordered {
    private final SecretMasterKeyProvider provider;
    private final ManagedSecretRepository repository;
    private final AuthUserRepository authUsers;
    @Override public int getOrder() { return Ordered.HIGHEST_PRECEDENCE+150; }
    @Override public void run(ApplicationArguments args) {
        boolean noEncryptedSecrets = repository.count()==0 && authUsers.countByTotpSecretEncryptedIsNotNull()==0;
        if(provider instanceof FileSecretMasterKeyProvider file)file.initializeIfEmpty(noEncryptedSecrets);
    }
}
