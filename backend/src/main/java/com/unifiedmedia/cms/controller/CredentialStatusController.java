package com.unifiedmedia.cms.controller;

import com.unifiedmedia.cms.security.FileSecretMasterKeyProvider;
import com.unifiedmedia.cms.security.SecretMasterKeyProvider;
import com.unifiedmedia.cms.security.store.CredentialVaultState;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

/** Read-only health, never a key download/reset endpoint. */
@RestController @RequiredArgsConstructor
@RequestMapping("/api/settings/credentials")
public class CredentialStatusController {
    private final CredentialVaultState state;
    private final SecretMasterKeyProvider provider;
    public record Status(boolean available,String code,long unreadable,boolean keyFileMissing) {}
    @GetMapping("/status") public Status status() {
        var health=state.status();
        boolean missing=provider instanceof FileSecretMasterKeyProvider file && !file.filePresent();
        return new Status(health.available(),health.code(),health.unreadable(),missing);
    }
}
