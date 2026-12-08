package com.unifiedmedia.cms.resources;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;

import static org.assertj.core.api.Assertions.*;

class FilesystemTemporaryFileServiceTest {
    @TempDir Path temp;
    private FilesystemTemporaryFileService service;
    @BeforeEach void setup() { service = new FilesystemTemporaryFileService(temp.resolve("resources").toString()); }

    @Test void workspaceCreationUsesExplicitTaskOwnership() throws Exception {
        UUID task = UUID.randomUUID();
        Path file = service.createWorkspaceFile(task,"book.epub");
        Files.writeString(file, "temporary fixture");
        assertThat(file.getFileName().toString()).isEqualTo("book.epub");
        assertThat(file).startsWith(temp.toRealPath());
        assertThat(service.releaseWorkspace(task).deleted()).isEqualTo(1);
        assertThat(file).doesNotExist();
    }

    @ParameterizedTest @NullAndEmptySource
    @ValueSource(strings = {" ", "..", "../other.txt", "/absolute.txt", "a/b", "a\\b", "a\n"})
    void invalidLogicalNamesCannotEscapeWorkspace(String name) {
        assertThatThrownBy(() -> service.createWorkspaceFile(UUID.randomUUID(), name))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(temp.resolve("resources")).doesNotExist();
    }

    @Test void sameLogicalNameNeverOverwritesAnotherExecution() throws Exception {
        UUID task = UUID.randomUUID();
        Path first = service.createWorkspaceFile(task, "book.epub");
        Files.writeString(first, "first");
        Path second = service.createWorkspaceFile(task, "book.epub");
        Files.writeString(second, "second");
        assertThat(first).isNotEqualTo(second);
        assertThat(Files.readString(first)).isEqualTo("first");
        assertThat(service.releaseWorkspace(task).deleted()).isEqualTo(2);
    }

    @Test void workspaceLookupSurvivesRestartAndCannotFindAnotherTasksFile() throws Exception {
        UUID task = UUID.randomUUID();
        Path file = service.createWorkspaceFile(task, "reading.pdfbook");
        Files.writeString(file, "OCR checkpoint");
        UUID otherTask = UUID.randomUUID();
        Path another = service.createWorkspaceFile(otherTask, "reading.pdfbook");
        Files.writeString(another, "Different task");

        var reopened = new FilesystemTemporaryFileService(temp.resolve("resources").toString());
        assertThat(reopened.findWorkspaceFile(task, "reading.pdfbook")).contains(file);
        assertThat(reopened.findWorkspaceFile(UUID.randomUUID(), "reading.pdfbook")).isEmpty();
        Files.delete(file);
        Files.createSymbolicLink(file, another);
        assertThat(reopened.findWorkspaceFile(task, "reading.pdfbook")).isEmpty();
    }

    @Test void releasesOnlyRequestedOwnerAndPreservesOtherTasks() throws Exception {
        UUID first = UUID.randomUUID(), second = UUID.randomUUID();
        Path a = service.createWorkspaceFile(first, "a.epub");
        Path b = service.createWorkspaceFile(second, "b.epub");
        service.releaseWorkspace(first);
        assertThat(a).doesNotExist();
        assertThat(b).exists();
        service.releaseWorkspace(second);
    }

    @Test void unknownOriginalAndEvenUnknownFileInsideRootAreNotDeleted() throws Exception {
        Path original = Files.writeString(temp.resolve("original.txt"), "original");
        Path staged = service.createStagingFile();
        Path unrelated = Files.writeString(staged.resolveSibling("unregistered.txt"), "not owned");
        assertThat(service.releaseFile(original).ignored()).isEqualTo(1);
        assertThat(service.releaseFile(unrelated).ignored()).isEqualTo(1);
        assertThat(original).exists();
        assertThat(unrelated).exists();
        service.releaseFile(staged);
    }

    @Test void stagingFilesAreUniqueAndReleaseIsIdempotent() {
        Path a = service.createStagingFile(), b = service.createStagingFile();
        assertThat(a).isNotEqualTo(b);
        assertThat(service.releaseFile(a).deleted()).isEqualTo(1);
        assertThat(service.releaseFile(a).ignored()).isEqualTo(1);
        assertThat(b).exists();
        service.releaseFile(b);
    }

    @Test void symlinkedManagementDirectoryIsRejectedBeforeWritingOutside() throws Exception {
        Path root = Files.createDirectory(temp.resolve("resources"));
        Path outside = Files.createDirectory(temp.resolve("outside"));
        Files.createSymbolicLink(root.resolve("staging"), outside);
        assertThatThrownBy(service::createStagingFile).isInstanceOf(IllegalStateException.class);
        try (var files = Files.list(outside)) { assertThat(files.count()).isZero(); }
    }

    @Test void replacedFileSymlinkIsNotFollowedAndFailureRetainsOwnership() throws Exception {
        Path file = service.createStagingFile();
        Path outside = Files.writeString(temp.resolve("original.txt"), "original");
        Files.delete(file);
        Files.createSymbolicLink(file, outside);
        assertThat(service.releaseFile(file).failed()).isEqualTo(1);
        assertThat(Files.readString(outside)).isEqualTo("original");
        Files.delete(file);
        Files.createFile(file);
        assertThat(service.releaseFile(file).deleted()).isEqualTo(1);
    }

    @Test void missingOwnerAndFilesystemRootAreRejected() {
        assertThatThrownBy(() -> service.createWorkspaceFile(null, "a.txt")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FilesystemTemporaryFileService("/")).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FilesystemTemporaryFileService(" ")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test void alreadyMissingRegisteredFileIsNotReportedAsADeletion() throws Exception {
        Path file = service.createStagingFile();
        Files.delete(file);
        var result = service.releaseFile(file);
        assertThat(result.deleted()).isZero();
        assertThat(result.failed()).isZero();
        assertThat(result.ignored()).isEqualTo(1);
    }

    @Test void failedCreationDoesNotLeaveAnEmptyAttemptDirectory() throws Exception {
        UUID owner = UUID.randomUUID();
        assertThatThrownBy(() -> service.createWorkspaceFile(owner, "x".repeat(300)))
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(temp.resolve("resources/workspaces").resolve(owner.toString())).doesNotExist();
    }
}
