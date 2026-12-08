package com.unifiedmedia.cms.storage.spi;
import com.unifiedmedia.cms.pipeline.spi.*;
import java.util.Objects;
/** Narrow host ports. Plugins borrow secrets and temporary files; they do not access host persistence. */
public record StoragePluginServices(PipelineSecretResolver secrets,TemporaryFileService temporaryFiles,FileContentCache fileCache,StorageCredentialUpdater credentials) {
    public StoragePluginServices(PipelineSecretResolver secrets,TemporaryFileService temporaryFiles,FileContentCache fileCache) {
        this(secrets,temporaryFiles,fileCache,(connection,field,expected,replacement)->false);
    }
    public StoragePluginServices {Objects.requireNonNull(secrets);Objects.requireNonNull(temporaryFiles);Objects.requireNonNull(fileCache);Objects.requireNonNull(credentials);}
}
