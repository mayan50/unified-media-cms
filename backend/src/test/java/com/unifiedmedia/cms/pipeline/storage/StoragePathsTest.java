package com.unifiedmedia.cms.pipeline.storage;

import com.unifiedmedia.cms.entity.StorageNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import java.nio.file.Path;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;

class StoragePathsTest {
    private StorageNode node(String provider) {
        return StorageNode.builder().id(UUID.randomUUID()).providerType(provider).build();
    }
    @Test void localAddressDoesNotDependOnWorkingDirectory() {
        var local = node("LOCAL");
        assertThat(StoragePaths.resource(local, "/AAA/DDD/book.txt")).isEqualTo("/AAA/DDD/book.txt");
        assertThat(StoragePaths.join(local, "/output", "books/book.epub")).isEqualTo("/output/books/book.epub");
        assertThatThrownBy(() -> StoragePaths.resource(local, "book.txt")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void remoteAddressHasOneProviderConvention() {
        assertThat(StoragePaths.resource(node("WEBDAV"), "/books/file.txt")).isEqualTo("/books/file.txt");
        assertThat(StoragePaths.resource(node("S3"), "/books/file.txt")).isEqualTo("books/file.txt");
        assertThat(StoragePaths.join(node("MINIO"), "/", "books/a.txt")).isEqualTo("books/a.txt");
        assertThat(StoragePaths.resource(node("WEBDAV"), "/name+%20.txt")).isEqualTo("/name+%20.txt");
    }
    @ParameterizedTest @ValueSource(strings={"../x", "/books/../x", "/books/./x", "http://other/x", "/x\\y", "/x\n"})
    void invalidAddressNeverNormalizesToAnotherResource(String path) {
        for (String provider : new String[]{"LOCAL","WEBDAV","S3"})
            assertThatThrownBy(() -> StoragePaths.resource(node(provider), path)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void noFileOperationAtProviderRoot() {
        for (String provider : new String[]{"LOCAL","WEBDAV","S3"})
            assertThatThrownBy(() -> StoragePaths.requireFile(node(provider), "/")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> StoragePaths.join(node("LOCAL"), "/out", "/override")).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void remoteDuplicateSlashesAreRejectedIncludingLeadingDoubleSlash() {
        for (String value : new String[]{"//", "//books/a.txt", "/books//a.txt"})
            assertThatThrownBy(() -> StoragePaths.remote(value)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void longResourceAddressesKeepTheirFullIdentityWithoutRelaxingTraversalChecks() {
        String path = "/" + "long-directory/".repeat(600) + "book.txt";
        assertThat(path.length()).isGreaterThan(8192);
        assertThat(StoragePaths.resource(node("LOCAL"), path)).isEqualTo(path);
        assertThat(StoragePaths.resource(node("WEBDAV"), path)).isEqualTo(path);
        assertThat(StoragePaths.resource(node("S3"), path)).isEqualTo(path.substring(1));
        for (String provider : new String[]{"LOCAL", "WEBDAV", "S3"}) {
            assertThatThrownBy(() -> StoragePaths.resource(node(provider), path + "/../other"))
                    .isInstanceOf(IllegalArgumentException.class);
        }
    }
}
