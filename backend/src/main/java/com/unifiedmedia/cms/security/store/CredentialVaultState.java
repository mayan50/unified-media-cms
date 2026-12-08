package com.unifiedmedia.cms.security.store;

import org.springframework.stereotype.Component;

/** Health metadata only. No ciphertext, plaintext, record identities or key material. */
@Component
public class CredentialVaultState {
    public record Status(boolean available,String code,long records,long unreadable) {}
    private volatile Status status=new Status(false,"INITIALIZING",0,0);
    public Status status() { return status; }
    public void update(boolean keyAvailable,long records,long unreadable) {
        status=new Status(keyAvailable && unreadable==0,
                !keyAvailable?"KEY_UNAVAILABLE":unreadable>0?"CREDENTIALS_UNREADABLE":"READY",records,unreadable);
    }
    public void requireWritable() {
        if(!status.available())throw new ManagedSecretStoreException("凭据暂不可用：请恢复原主密钥文件并重启服务，本次未保存凭据");
    }
}
