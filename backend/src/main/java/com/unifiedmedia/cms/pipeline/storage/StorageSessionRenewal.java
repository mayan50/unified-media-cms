package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import com.unifiedmedia.cms.security.store.ManagedSecretStore;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.*;

/** Only the owning provider may renew a declared secret on the unchanged connection. */
@Service
@RequiredArgsConstructor
public class StorageSessionRenewal {
    private final StorageNodeRepository nodes;
    private final StorageProviderRegistry providers;
    private final ManagedSecretStore secrets;

    @Transactional(propagation=Propagation.REQUIRES_NEW)
    public boolean replace(String provider,StorageConnection snapshot,String field,char[] expected,char[] replacement) {
        var extension=providers.capture().get(provider);
        if(extension==null||!provider.equals(snapshot.getProviderType())||expected.length==0||replacement.length==0||replacement.length>16384)
            throw new IllegalArgumentException("存储会话更新无效");
        if(extension.definition().configuration().fields().stream().noneMatch(f->f.key().equals(field)&&f.sensitive()))
            throw new IllegalArgumentException("存储会话字段未声明");
        var node=nodes.lockResourceConnection(snapshot.getId()).orElseThrow(()->new IllegalStateException("存储连接不存在"));
        if(!provider.equals(node.getProviderType())||Boolean.TRUE.equals(node.getIsMaintaining()))return false;
        for(String key:extension.definition().identityFields())if(!Objects.equals(snapshot.getConfig().get(key),node.getConfig().get(key)))return false;
        Object value=node.getConfig().get(field);
        if(!Objects.equals(value,snapshot.getConfig().get(field))||!(value instanceof Map<?,?> map))return false;
        var ref=SecretRef.fromMap(map);
        if(!ref.getScheme().equals("managed"))return false;
        UUID id=UUID.fromString(ref.getReference());byte[] current=secrets.resolve(id),before=new String(expected).getBytes(StandardCharsets.UTF_8),after=new String(replacement).getBytes(StandardCharsets.UTF_8);
        try {
            if(!MessageDigest.isEqual(current,before))return false;
            secrets.replace(id,after);return true;
        } finally {Arrays.fill(current,(byte)0);Arrays.fill(before,(byte)0);Arrays.fill(after,(byte)0);}
    }
}
