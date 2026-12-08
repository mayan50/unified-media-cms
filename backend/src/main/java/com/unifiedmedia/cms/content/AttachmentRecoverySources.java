package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.core.MediaSourceReference;
import com.unifiedmedia.cms.security.*;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** Private recovery provenance, bound to the attachment and its exact verified bytes. */
@Service @RequiredArgsConstructor
public class AttachmentRecoverySources {
    private final JdbcTemplate jdbc;
    private final SecretCipher cipher;
    private final SecretMasterKeyProvider masterKey;
    @Transactional(propagation=Propagation.MANDATORY)
    public void remember(UUID id,String hash,MediaSourceReference source) {
        boolean downloadable=source!=null && Set.of(MediaSourceReference.Scheme.HTTP,MediaSourceReference.Scheme.HTTPS).contains(source.getScheme());
        // An optional recovery hint must not make an otherwise verified publication
        // fail in installations without encryption enabled. Never store its URL in plaintext.
        if(downloadable&&!masterKey.isAvailable())return;
        jdbc.update("DELETE FROM attachment_recovery_sources WHERE attachment_id=?",id);
        if(!downloadable)return;
        byte[] plain=source.getReference().getBytes(StandardCharsets.UTF_8);
        EncryptedSecret sealed;
        try {sealed=cipher.encrypt(plain,aad(id,hash));} finally {Arrays.fill(plain,(byte)0);}
        jdbc.update("INSERT INTO attachment_recovery_sources VALUES(?,?,?,?,?)",id,hash,sealed.getKeyVersion(),sealed.getNonce(),sealed.getCiphertext());
    }
    public Optional<MediaSourceReference> source(UUID id,String hash) {
        return jdbc.query("SELECT key_version,nonce,ciphertext FROM attachment_recovery_sources WHERE attachment_id=? AND content_hash=?",(r,i)->{
            var sealed=new EncryptedSecret(EncryptedSecret.ALGORITHM_AES_256_GCM,r.getInt(1),r.getBytes(2),r.getBytes(3));
            byte[] plain=cipher.decrypt(sealed,aad(id,hash));
            try {return MediaSourceReference.parse(new String(plain,StandardCharsets.UTF_8));}finally{Arrays.fill(plain,(byte)0);}
        },id,hash).stream().findFirst();
    }
    private static byte[] aad(UUID id,String hash){return ("attachment-recovery:v1:"+id+":"+hash).getBytes(StandardCharsets.UTF_8);}
}
