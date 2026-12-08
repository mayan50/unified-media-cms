package com.unifiedmedia.cms.library.manifest;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.DigestUtil;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;

/**
 * 清单读写与指纹。序列化口径在本类唯一收敛，避免多处 ObjectMapper 配置漂移。
 */
@Component
public class ManifestCodec {

    private final ObjectMapper mapper = new ObjectMapper()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES);

    public byte[] write(CollectionManifest manifest) {
        try {
            return mapper.writerWithDefaultPrettyPrinter()
                    .writeValueAsBytes(manifest);
        } catch (Exception e) {
            throw new IllegalStateException("清单序列化失败", e);
        }
    }

    public CollectionManifest read(byte[] bytes) {
        try {
            CollectionManifest manifest = mapper.readValue(bytes, CollectionManifest.class);
            if (!CollectionManifest.KIND.equals(manifest.kind())
                    || manifest.manifestVersion() > CollectionManifest.CURRENT_VERSION) {
                throw new IllegalArgumentException(
                        "清单类型或版本不受支持: " + manifest.kind() + " v" + manifest.manifestVersion());
            }
            return manifest;
        } catch (IllegalArgumentException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("清单反序列化失败", e);
        }
    }

    /** 对规范序列化字节取 SHA-256，作为数据库/资料文件同修订协调依据。 */
    public String sha256(CollectionManifest manifest) {
        return DigestUtil.computeBytesHash(write(manifest));
    }

    public String sha256(byte[] bytes) {
        return DigestUtil.computeBytesHash(bytes);
    }

    public String asUtf8(byte[] bytes) {
        return new String(bytes, StandardCharsets.UTF_8);
    }
}
