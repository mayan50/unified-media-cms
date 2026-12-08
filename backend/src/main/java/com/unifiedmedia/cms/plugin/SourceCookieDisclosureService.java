package com.unifiedmedia.cms.plugin;

import com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolver;
import com.unifiedmedia.cms.pipeline.spi.PipelineSecretResolutionException;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

/** Explicit user-requested disclosure only. Ordinary configuration APIs stay redacted. */
@Service @RequiredArgsConstructor
public class SourceCookieDisclosureService {
    private final NodeDefaultSettingsService defaults;
    private final PipelineSecretResolver secrets;
    public record RevealedCookie(String value) {
        @Override public String toString(){return "RevealedCookie[value=***]";}
    }
    @Transactional(readOnly=true)
    public RevealedCookie reveal(String plugin,String type) {
        var view=defaults.view(plugin,type); // Resolve ownership before touching a secret.
        if(!view.cookie().supported()) throw new IllegalArgumentException("此能力没有Cookie配置");
        Object reference=defaults.searchCookieReference(type);
        if(reference==null) return new RevealedCookie("");
        try(var secret=secrets.resolveSensitiveValue(reference).orElse(null)) {
            if(secret==null) throw new PipelineSecretResolutionException("来源Cookie不可读取");
            byte[] bytes=secret.copyBytes();
            try {
                if(bytes.length==0) throw new PipelineSecretResolutionException("来源Cookie不可读取");
                return new RevealedCookie(StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
            } catch(java.nio.charset.CharacterCodingException invalid) {
                throw new PipelineSecretResolutionException("来源Cookie不可读取");
            } finally{Arrays.fill(bytes,(byte)0);}
        }
    }
}
