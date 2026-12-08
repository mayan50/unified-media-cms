package com.unifiedmedia.cms.resources;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.executor.strategies.SandboxTransferStrategy;
import com.unifiedmedia.cms.pipeline.storage.LocalStorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

class WorkspacePublicationLifetimeTest {
    @TempDir Path temp;

    @Test void publishingToTwoDestinationsDoesNotDeleteTheSharedWorkingFile() throws Exception {
        var resources = new FilesystemTemporaryFileService(temp.resolve("temporary").toString());
        UUID task = UUID.randomUUID();
        Path working = resources.createWorkspaceFile(task, "book.epub");
        Files.writeString(working, "publication fixture");
        Path library = Files.createDirectory(temp.resolve("library"));
        StorageNode node = StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL")
                .build();
        var strategy = new SandboxTransferStrategy(new StorageAdapterRegistry(List.of(new LocalStorageAdapter(new LocalWriteStagingService(temp.resolve("temporary").toString())))));
        var command = VfsSaveCommand.fromSandbox(working.toFile(), MediaCategory.BOOK,
                AssetRole.EPUB_CONVERTED, TargetEntityType.ASSET_FILE, "book.epub");
        strategy.transfer(command, node, library.resolve("first/book.epub").toString());
        assertThat(working).exists();
        strategy.transfer(command, node, library.resolve("second/book.epub").toString());
        resources.releaseWorkspace(task);
        assertThat(working).doesNotExist();
        assertThat(Files.readString(library.resolve("first/book.epub"))).isEqualTo("publication fixture");
        assertThat(Files.readString(library.resolve("second/book.epub"))).isEqualTo("publication fixture");
    }

    @Test void failedPublicationKeepsWorkingFileAvailableForRetry() throws Exception {
        var resources = new FilesystemTemporaryFileService(temp.resolve("temporary").toString());
        UUID task = UUID.randomUUID();
        Path working = resources.createWorkspaceFile(task, "book.epub");
        Files.writeString(working, "retry fixture");
        Path library = Files.createDirectory(temp.resolve("library"));
        StorageNode node = StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL")
                .isReadonly(true).build();
        var strategy = new SandboxTransferStrategy(new StorageAdapterRegistry(List.of(new LocalStorageAdapter(new LocalWriteStagingService(temp.resolve("temporary").toString())))));
        var command = VfsSaveCommand.fromSandbox(working.toFile(), MediaCategory.BOOK,
                AssetRole.EPUB_CONVERTED, TargetEntityType.ASSET_FILE, "book.epub");
        assertThatThrownBy(() -> strategy.transfer(command, node, library.resolve("book.epub").toString())).isInstanceOf(RuntimeException.class);
        assertThat(Files.readString(working)).isEqualTo("retry fixture");
        node.setIsReadonly(false);
        strategy.transfer(command, node, library.resolve("book.epub").toString());
        resources.releaseWorkspace(task);
        assertThat(Files.readString(library.resolve("book.epub"))).isEqualTo("retry fixture");
    }
}
