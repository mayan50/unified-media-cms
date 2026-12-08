package com.unifiedmedia.cms.storage.spi;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import org.pf4j.ExtensionPoint;
import java.util.*;
/** Independently packaged provider. Declaration/validation must be deterministic and perform no I/O. */
public interface StorageProviderPlugin extends ExtensionPoint {
    StorageProviderDefinition definition();
    StorageAdapter createAdapter(StoragePluginServices services);
    /** Input is a temporary copy, cleared by the host after this method returns. */
    default StorageLoginFlow beginLogin(String method,char[] input){throw new UnsupportedOperationException("该存储不支持登录");}
    /** Receives ordinary values and configured secret NAMES, never plaintext or secret references. */
    default void validateConfiguration(Map<String,Object> ordinary,Set<String> configuredSecrets) { }
}
