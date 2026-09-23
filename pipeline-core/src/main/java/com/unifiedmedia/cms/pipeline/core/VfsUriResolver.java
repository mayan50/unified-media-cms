package com.unifiedmedia.cms.pipeline.core;

/**
 * Resolves VFS URI strings into concrete file information.
 * 
 * VFS URI format: {providerType}://{nodeId}/{relativePath}
 * Example: local://a1b2c3d4-e5f6-7890-abcd-ef1234567890/covers/cover.jpg
 * 
 * Interface lives in pipeline-core (no Spring/DB dependency).
 * Implementation lives in backend (injects Spring beans).
 */
public interface VfsUriResolver {

    /**
     * Parse a VFS URI and return the underlying physical file info.
     *
     * @param vfsUri the VFS URI string
     * @return resolved VfsFile, or null if the URI is malformed or the file doesn't exist
     */
    VfsFile resolve(String vfsUri);

    /**
     * Check whether a VFS URI points to an existing file.
     *
     * @param vfsUri the VFS URI string
     * @return true if the file exists
     */
    boolean exists(String vfsUri);

    /**
     * Convert a VFS URI to the public-facing proxy HTTP URL.
     *
     * @param vfsUri the internal VFS URI
     * @return proxy URL like /api/vfs/proxy?uri=local://...
     */
    String toProxyUrl(String vfsUri);
}
