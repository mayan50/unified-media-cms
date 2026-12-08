package com.unifiedmedia.cms.storage.spi;

import com.unifiedmedia.cms.pipeline.core.StorageConnection;

/** Renew an existing session; never creates a connection or changes its account. */
@FunctionalInterface
public interface StorageCredentialUpdater {
    boolean replaceIfCurrent(StorageConnection connection,String field,char[] expected,char[] replacement);
}
