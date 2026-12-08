package com.unifiedmedia.cms.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.Arrays;
import static org.assertj.core.api.Assertions.*;

class FileSecretMasterKeyProviderTest {
    @TempDir Path root;
    @Test void emptyStoreGeneratesPersistentPrivateKeyAndRestartReusesIt() throws Exception {
        var file=root.resolve("private/master.key");var first=new FileSecretMasterKeyProvider(file);
        assertThat(first.isAvailable()).isFalse();first.initializeIfEmpty(true);
        assertThat(first.isAvailable()).isTrue();byte[] before=Files.readAllBytes(file);
        var after=new FileSecretMasterKeyProvider(file);after.initializeIfEmpty(true);
        assertThat(after.requireKey().getEncoded()).isEqualTo(first.requireKey().getEncoded());
        assertThat(Files.readAllBytes(file)).isEqualTo(before);
        assertThat(Files.getPosixFilePermissions(file)).isEqualTo(PosixFilePermissions.fromString("rw-------"));
        assertThat(first.toString()).doesNotContain(new String(before));
    }
    @Test void missingFileWithExistingCredentialsNeverGeneratesAReplacement() {
        var file=root.resolve("master.key");var provider=new FileSecretMasterKeyProvider(file);
        provider.initializeIfEmpty(false);
        assertThat(provider.isAvailable()).isFalse();assertThat(Files.exists(file)).isFalse();
        assertThatThrownBy(provider::requireKey).isInstanceOf(MasterKeyUnavailableException.class);
    }
    @Test void corruptKeyFileDoesNotThrowAndIsNeverOverwritten() throws Exception {
        var file=root.resolve("master.key");Files.writeString(file,"fixture-not-a-key");
        Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));
        var provider=new FileSecretMasterKeyProvider(file);provider.initializeIfEmpty(true);
        assertThat(provider.isAvailable()).isFalse();assertThat(Files.readString(file)).isEqualTo("fixture-not-a-key");
    }
    @Test void deletionThenRestorationKeepsTheOriginalCiphertextUsable() throws Exception {
        var file=root.resolve("master.key");var original=new FileSecretMasterKeyProvider(file);original.initializeIfEmpty(true);
        byte[] backup=Files.readAllBytes(file),aad="fixture-only-aad".getBytes(),plain="fixture-only-credential".getBytes();
        var encrypted=new SecretCipher(original).encrypt(plain,aad);Files.delete(file);
        var missing=new FileSecretMasterKeyProvider(file);missing.initializeIfEmpty(false);
        assertThat(missing.isAvailable()).isFalse();assertThat(Files.exists(file)).isFalse();
        Files.write(file,backup);Files.setPosixFilePermissions(file,PosixFilePermissions.fromString("rw-------"));
        var restored=new FileSecretMasterKeyProvider(file);
        assertThat(new SecretCipher(restored).decrypt(encrypted,aad)).isEqualTo(plain);Arrays.fill(backup,(byte)0);
    }
    @Test void unsafeOrSymlinkFilesDisableCredentialsInsteadOfCrashing() throws Exception {
        var target=root.resolve("target.key");var link=root.resolve("master.key");
        var original=new FileSecretMasterKeyProvider(target);original.initializeIfEmpty(true);
        Files.createSymbolicLink(link,target);
        assertThat(new FileSecretMasterKeyProvider(link).isAvailable()).isFalse();
        Files.setPosixFilePermissions(target,PosixFilePermissions.fromString("rw-r--r--"));
        assertThat(new FileSecretMasterKeyProvider(target).isAvailable()).isFalse();
    }
    @Test void concurrentInitializationDoesNotReplaceAnotherProcessesKey() throws Exception {
        var file=root.resolve("master.key");var first=new FileSecretMasterKeyProvider(file);var second=new FileSecretMasterKeyProvider(file);
        var executor=java.util.concurrent.Executors.newFixedThreadPool(2);
        try {var a=executor.submit(()->first.initializeIfEmpty(true));var b=executor.submit(()->second.initializeIfEmpty(true));a.get();b.get();}
        finally {executor.shutdownNow();}
        var restarted=new FileSecretMasterKeyProvider(file);assertThat(restarted.isAvailable()).isTrue();
        for(var provider:java.util.List.of(first,second))if(provider.isAvailable())
            assertThat(provider.requireKey().getEncoded()).isEqualTo(restarted.requireKey().getEncoded());
    }
}
