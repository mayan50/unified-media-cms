package com.unifiedmedia.cms.security;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import javax.crypto.SecretKey;

/** A local, persistent key. Missing/corrupt files disable credentials, not the application.
 * Never generate a replacement when encrypted records already exist. */
public final class FileSecretMasterKeyProvider implements SecretMasterKeyProvider {
    private final Path file;
    private volatile SecretMasterKeyProvider delegate=SecretMasterKeyProvider.fromBase64("");

    public FileSecretMasterKeyProvider(Path file) {
        this.file=file.toAbsolutePath().normalize();
        load();
    }

    public Path file() { return file; }
    public boolean filePresent() { return Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS); }
    @Override public boolean isAvailable() { return delegate.isAvailable(); }
    @Override public SecretKey requireKey() { return delegate.requireKey(); }

    /** Called after migrations. An existing file is always preserved, including an invalid one. */
    public synchronized void initializeIfEmpty(boolean empty) {
        if(!empty || Files.exists(file,LinkOption.NOFOLLOW_LINKS)) { load(); return; }
        byte[] key=new byte[REQUIRED_KEY_BYTES],encoded=null;
        try {
            var parent=file.getParent();
            if(Files.isSymbolicLink(parent))return;
            if(!Files.exists(parent)) {
                if(file.getFileSystem().supportedFileAttributeViews().contains("posix"))
                    Files.createDirectories(parent,PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rwx------")));
                else Files.createDirectories(parent);
            }
            new SecureRandom().nextBytes(key);encoded=Base64.getEncoder().encode(key);
            // CREATE_NEW refuses to overwrite any concurrently created key.
            var attributes=file.getFileSystem().supportedFileAttributeViews().contains("posix")
                    ? new java.nio.file.attribute.FileAttribute<?>[]{PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString("rw-------"))}
                    : new java.nio.file.attribute.FileAttribute<?>[0];
            try(var channel=FileChannel.open(file,java.util.Set.of(StandardOpenOption.CREATE_NEW,StandardOpenOption.WRITE),attributes)) {
                var buffer=ByteBuffer.wrap(encoded);while(buffer.hasRemaining())channel.write(buffer);channel.force(true);
            }
        } catch(IOException | SecurityException ignored) {
            // No paths, key material or raw filesystem errors in application logs.
        } finally {
            Arrays.fill(key,(byte)0);if(encoded!=null)Arrays.fill(encoded,(byte)0);
        }
        load();
    }

    private void load() {
        delegate=SecretMasterKeyProvider.fromBase64("");
        byte[] content=null;
        try {
            if(!filePresent() || Files.isSymbolicLink(file.getParent()) || Files.size(file)>256)return;
            if(file.getFileSystem().supportedFileAttributeViews().contains("posix")) {
                var permissions=Files.getPosixFilePermissions(file,LinkOption.NOFOLLOW_LINKS);
                if(permissions.stream().anyMatch(p->p.name().startsWith("GROUP_")||p.name().startsWith("OTHERS_")))return;
            }
            // NOFOLLOW also closes the final-component symlink race.
            try(var channel=FileChannel.open(file,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
                if(channel.size()>256)return;
                var buffer=ByteBuffer.allocate(257);while(channel.read(buffer)>0) {if(!buffer.hasRemaining())return;}
                content=Arrays.copyOf(buffer.array(),buffer.position());Arrays.fill(buffer.array(),(byte)0);
            }
            delegate=SecretMasterKeyProvider.fromBase64(new String(content,java.nio.charset.StandardCharsets.US_ASCII));
        } catch(IOException | SecurityException | MasterKeyConfigurationException ignored) {
            // Unavailable; restore the original file, never overwrite it with a new key.
        } finally {if(content!=null)Arrays.fill(content,(byte)0);}
    }

    @Override public String toString() { return "FileSecretMasterKeyProvider[available="+isAvailable()+"]"; }
}
