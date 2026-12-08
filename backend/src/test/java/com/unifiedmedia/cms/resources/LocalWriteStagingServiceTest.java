package com.unifiedmedia.cms.resources;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.assertj.core.api.Assertions.*;

class LocalWriteStagingServiceTest {
    @TempDir Path temp;
    LocalWriteStagingService service() { return new LocalWriteStagingService(temp.resolve("temporary").toString()); }
    Path ledger() { return temp.resolve("temporary/local-write-ledger"); }

    @Test void partialWriteIsPreciselyReclaimedAfterServiceRestart() throws Exception {
        var first=service(); var stage=first.create(temp); Files.writeString(stage.path(),"partial bytes");
        Path path=stage.path(); first.close(); // simulate process releasing its OS lock, not a normal Stage.close
        try(var restarted=service()) {
            assertThat(restarted.recover().deleted()).isEqualTo(1);
            assertThat(path).doesNotExist();
            assertThat(restarted.recover().deleted()).isZero();
        }
    }
    @Test void activeWriteSurvivesOtherServiceRecovery() throws Exception {
        try(var writer=service(); var other=service(); var stage=writer.create(temp)) {
            Files.writeString(stage.path(),"active");
            assertThat(other.recover().retained()).isEqualTo(1);
            assertThat(Files.readString(stage.path())).isEqualTo("active");
        }
    }
    @Test void movedFinalFileIsNeverCleanedByStagingRecovery() throws Exception {
        var first=service(); var stage=first.create(temp); Files.writeString(stage.path(),"final bytes");
        Path published=temp.resolve("book.epub"); Files.move(stage.path(),published); first.close();
        try(var restarted=service()) { assertThat(restarted.recover().deleted()).isEqualTo(1); }
        assertThat(Files.readString(published)).isEqualTo("final bytes");
    }
    @Test void replacementAtStagingLocatorIsRetained() throws Exception {
        var first=service(); var stage=first.create(temp); Path path=stage.path();
        // Keep the old inode alive so the test cannot accidentally reuse its fileKey.
        Files.move(path,temp.resolve("held-old-inode")); Files.writeString(path,"unrelated new file"); first.close();
        try(var restarted=service()) { assertThat(restarted.recover().retained()).isEqualTo(1); }
        assertThat(Files.readString(path)).isEqualTo("unrelated new file");
    }
    @Test void substitutedSymlinkDoesNotDeleteUserFileOrLink() throws Exception {
        var first=service(); var stage=first.create(temp); Path path=stage.path();
        Files.delete(path); Path original=Files.writeString(temp.resolve("original.txt"),"protected");
        Files.createSymbolicLink(path,original); first.close();
        try(var restarted=service()) { assertThat(restarted.recover().retained()).isEqualTo(1); }
        assertThat(Files.isSymbolicLink(path)).isTrue(); assertThat(Files.readString(original)).isEqualTo("protected");
    }
    @Test void unregisteredLookalikeIsNeverScannedInOutputDirectory() throws Exception {
        Path unknown=Files.writeString(temp.resolve(".cms-write-"+UUID.randomUUID()+".pending"),"not ours");
        try(var service=service()) { assertThat(service.recover().deleted()).isZero(); }
        assertThat(Files.readString(unknown)).isEqualTo("not ours");
    }
    @Test void missingIdentityWindowRetainsLocatorForInspection() throws Exception {
        var first=service(); var stage=first.create(temp); Path path=stage.path(); first.close();
        // Reproduce the durable locator before the newly-created file identity was recorded.
        Path record;
        try(var entries=Files.list(ledger())) { record=entries.filter(p->p.toString().endsWith(".properties")).findFirst().orElseThrow(); }
        Properties p=new Properties(); try(var in=Files.newInputStream(record)) { p.load(in); }
        p.setProperty("fileKey",""); try(var out=Files.newOutputStream(record)) { p.store(out,null); }
        try(var restarted=service()) { assertThat(restarted.recover().retained()).isEqualTo(1); }
        assertThat(path).exists(); assertThat(record).exists();
    }
    @Test void normalCloseIsIdempotentAndRemovesOnlyItsLedgerAndStaging() throws Exception {
        Path original=Files.writeString(temp.resolve("original.txt"),"source");
        try(var service=service()) {
            var stage=service.create(temp); Path path=stage.path(); stage.close(); stage.close();
            assertThat(path).doesNotExist();
            try(var entries=Files.list(ledger())) { assertThat(entries.toList()).isEmpty(); }
            assertThat(stage.toString()).doesNotContain(temp.toString());
        }
        assertThat(Files.readString(original)).isEqualTo("source");
    }

    @Test void abruptJvmExitLeavesRegisteredPartialWriteRecoverable() throws Exception {
        Process process=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin/java").toString(),
                "-cp",System.getProperty("java.class.path"),CrashWriter.class.getName(),temp.toString())
                .redirectErrorStream(true).redirectOutput(temp.resolve("child.log").toFile()).start();
        try {
            assertThat(process.waitFor(15,java.util.concurrent.TimeUnit.SECONDS)).isTrue();
            assertThat(process.exitValue()).isZero();
            try(var entries=Files.list(temp)) {
                assertThat(entries.filter(p->p.getFileName().toString().startsWith(".cms-write-")).toList()).hasSize(1);
            }
            try(var restarted=service()) { assertThat(restarted.recover().deleted()).isEqualTo(1); }
            try(var entries=Files.list(temp)) {
                assertThat(entries.filter(p->p.getFileName().toString().startsWith(".cms-write-")).toList()).isEmpty();
            }
        } finally { if(process.isAlive()) { process.destroyForcibly(); process.waitFor(5,java.util.concurrent.TimeUnit.SECONDS); } }
    }
    public static class CrashWriter {
        public static void main(String[] args) throws Exception {
            Path base=Path.of(args[0]);
            var service=new LocalWriteStagingService(base.resolve("temporary").toString());
            var stage=service.create(base); Files.writeString(stage.path(),"partial interrupted output");
            Runtime.getRuntime().halt(0); // no close/finally/shutdown hooks in this isolated child JVM
        }
    }

    @Test void mismatchedCreationTimeIsNotAssumedToBeTheAllocatedFile() throws Exception {
        var first=service(); var stage=first.create(temp); Path path=stage.path(); first.close();
        Path record;
        try(var entries=Files.list(ledger())) { record=entries.filter(p->p.toString().endsWith(".properties")).findFirst().orElseThrow(); }
        Properties p=new Properties(); try(var in=Files.newInputStream(record)) { p.load(in); }
        p.setProperty("creationTime","2000-01-01T00:00:00Z");
        try(var out=Files.newOutputStream(record)) { p.store(out,null); }
        try(var restarted=service()) { assertThat(restarted.recover().retained()).isEqualTo(1); }
        assertThat(path).exists();
    }
}
