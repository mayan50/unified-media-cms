package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.executor.PublicationTargetLock;
import com.unifiedmedia.cms.pipeline.storage.*;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.jdbc.core.*;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.SimpleTransactionStatus;

import java.nio.file.*;
import java.sql.ResultSet;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class SourceDirectoryOperationsTest {
    @TempDir Path root;
    StorageNode node;
    StorageNodeRepository nodes;
    JdbcTemplate jdbc;
    SourceFileOperations operations;
    StorageAdapter adapter;
    final List<String> managed=new ArrayList<>(),active=new ArrayList<>();

    @BeforeEach @SuppressWarnings({"unchecked","rawtypes"}) void setup() {
        node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").connectionConfig("{}").build();
        nodes=mock(StorageNodeRepository.class);
        when(nodes.findById(node.getId())).thenReturn(Optional.of(node));
        when(nodes.lockResourceConnection(node.getId())).thenReturn(Optional.of(node));
        adapter=mock(StorageAdapter.class);
        when(adapter.supports()).thenReturn("LOCAL");
        when(adapter.supportsSourceMutation()).thenReturn(true);
        var adapters=new StorageAdapterRegistry(List.of(adapter));
        jdbc=mock(JdbcTemplate.class);
        when(jdbc.query(anyString(),any(RowMapper.class))).thenAnswer(call->{
            String sql=call.getArgument(0);
            List<String> paths=sql.contains("asset_files")?managed:sql.contains("pipeline_tasks")?active:List.of();
            var rows=new ArrayList<>();
            RowMapper mapper=call.getArgument(1);
            for(String path:paths){var row=mock(ResultSet.class);when(row.getObject(1,UUID.class)).thenReturn(node.getId());when(row.getString(2)).thenReturn(path);rows.add(mapper.mapRow(row,rows.size()));}
            return rows;
        });
        var publication=mock(PublicationTargetLock.class);
        doAnswer(call->{((Runnable)call.getArgument(2)).run();return null;}).when(publication).run(any(),anyString(),any());
        var manager=mock(PlatformTransactionManager.class);
        when(manager.getTransaction(any())).thenReturn(new SimpleTransactionStatus());
        operations=new SourceFileOperations(nodes,adapters,jdbc,publication,manager,root.resolve("managed").toString(),root.resolve("temp").toString(),root.resolve("secret/key").toString());
    }
    SourceFileOperations.Request request(Path path,SourceFileOperations.Action action,String name) {
        return new SourceFileOperations.Request(node.getId(),path.getParent()==null?"/":path.getParent().toString(),List.of(path.toString()),action,name);
    }
    Path folder(String name) throws Exception {
        Path path=Files.createDirectories(root.resolve(name).resolve("nested/deep"));
        Files.writeString(path.resolve("book.txt"),"book");
        return root.resolve(name);
    }

    @Test void previewHundredNestedFilesIsReadOnlyAndDeleteUsesConfirmation() throws Exception {
        Path directory=folder("input");
        for(int i=1;i<100;i++)Files.writeString(directory.resolve("nested/deep/"+i+".txt"),"fixture");
        var preview=operations.preview(request(directory,SourceFileOperations.Action.DELETE,null));
        var item=preview.items().get(0);
        assertThat(item.allowed()).isTrue();assertThat(item.directory()).isTrue();
        assertThat(item.fileCount()).isEqualTo(100);assertThat(item.directoryCount()).isEqualTo(3);assertThat(item.entries()).hasSize(103);
        try(var entries=Files.walk(directory)){assertThat(entries.count()).isEqualTo(103);}
        assertThatThrownBy(()->operations.submit(request(directory,SourceFileOperations.Action.DELETE,null))).hasMessageContaining("先预览");
        assertThat(Files.exists(directory)).isTrue();
        assertThat(operations.execute(preview.token()).items().get(0).completed()).isTrue();
        assertThat(Files.exists(directory)).isFalse();
        verify(jdbc,never()).update(anyString());
    }

    @Test void additionsRemovalAndReplacementInvalidateEntireTreeBeforeDeletingAnything() throws Exception {
        for(String mutation:List.of("add","remove","replace")) {
            Path directory=folder(mutation);
            Path stable=Files.writeString(directory.resolve("stable.txt"),"stable");
            var preview=operations.preview(request(directory,SourceFileOperations.Action.DELETE,null));
            Path book=directory.resolve("nested/deep/book.txt");
            if(mutation.equals("add"))Files.writeString(directory.resolve("new.txt"),"new");
            else if(mutation.equals("remove"))Files.delete(book);
            else {Path replacement=Files.writeString(root.resolve("replacement.txt"),"book");Files.move(replacement,book,StandardCopyOption.REPLACE_EXISTING);}
            var outcome=operations.execute(preview.token()).items().get(0);
            assertThat(outcome.completed()).isFalse();assertThat(Files.exists(stable)).isTrue();assertThat(Files.isDirectory(directory.resolve("nested"))).isTrue();
        }
    }

    @Test void renameChecksEntireTreeAndDestinationCollisionWithoutOverwriting() throws Exception {
        Path directory=folder("input");
        var rename=operations.preview(request(directory,SourceFileOperations.Action.RENAME,"renamed"));
        assertThat(operations.execute(rename.token()).items().get(0).completed()).isTrue();
        Path renamed=root.resolve("renamed");assertThat(Files.exists(renamed.resolve("nested/deep/book.txt"))).isTrue();
        var collision=operations.preview(request(renamed,SourceFileOperations.Action.RENAME,"occupied"));
        Files.createDirectory(root.resolve("occupied"));
        assertThat(operations.execute(collision.token()).items().get(0).completed()).isFalse();assertThat(Files.exists(renamed)).isTrue();
    }

    @Test void protectedAncestorsActiveInputsAndHardlinkAliasesBlockWholeFolder() throws Exception {
        Path parent=folder("parent");
        managed.add(parent.resolve("nested/deep/book.txt").toString());
        assertThat(operations.preview(request(parent,SourceFileOperations.Action.DELETE,null)).items().get(0).allowed()).isFalse();
        managed.clear();active.add(parent.resolve("nested/deep/book.txt").toString());
        assertThat(operations.preview(request(parent,SourceFileOperations.Action.DELETE,null)).items().get(0).allowed()).isFalse();
        active.clear();
        Path managedFile=Files.writeString(Files.createDirectories(root.resolve("managed")).resolve("book.txt"),"managed");
        Files.createLink(parent.resolve("alias.txt"),managedFile);managed.add(managedFile.toString());
        assertThat(operations.preview(request(parent,SourceFileOperations.Action.DELETE,null)).items().get(0).allowed()).isFalse();
        assertThat(Files.exists(parent.resolve("alias.txt"))).isTrue();
        managed.clear();active.add(managedFile.toString());
        assertThat(operations.preview(request(parent,SourceFileOperations.Action.DELETE,null)).items().get(0).allowed()).isFalse();
    }

    @Test void systemAncestorSymlinkReadOnlyAndConnectionChangesAreBlocked() throws Exception {
        assertThat(operations.preview(request(root,SourceFileOperations.Action.DELETE,null)).items().get(0).allowed()).isFalse();
        assertThatThrownBy(()->operations.preview(request(Path.of("/"),SourceFileOperations.Action.DELETE,null))).isInstanceOf(IllegalArgumentException.class);
        Path parent=Files.createDirectories(root.resolve("ordinary"));
        Files.createSymbolicLink(parent.resolve("cycle"),parent);
        assertThat(operations.preview(request(parent,SourceFileOperations.Action.DELETE,null)).items().get(0).allowed()).isFalse();
        Path directory=folder("input");
        var preview=operations.preview(request(directory,SourceFileOperations.Action.DELETE,null));
        node.setConnectionConfig("{\"changed\":true}");
        assertThat(operations.execute(preview.token()).items().get(0).completed()).isFalse();
        node.setIsReadonly(true);
        assertThatThrownBy(()->operations.preview(request(directory,SourceFileOperations.Action.DELETE,null))).hasMessageContaining("只读");
        node.setIsReadonly(false);
    }

    @Test void mixedBatchKeepsFileBehaviorAndReportsProtectedDirectorySeparately() throws Exception {
        Path directory=folder("blocked");managed.add(directory.resolve("nested/deep/book.txt").toString());
        Path file=Files.writeString(root.resolve("ordinary.txt"),"ordinary");
        var revision=new StorageAdapter.SourceRevision("revision");when(adapter.sourceRevision(node,file.toString())).thenReturn(revision);
        var request=new SourceFileOperations.Request(node.getId(),root.toString(),List.of(directory.toString(),file.toString()),SourceFileOperations.Action.DELETE,null);
        var preview=operations.preview(request);
        assertThat(preview.items()).extracting(SourceFileOperations.Item::allowed).containsExactly(false,true);
        var result=operations.execute(preview.token());
        assertThat(result.items()).extracting(SourceFileOperations.Outcome::completed).containsExactly(false,true);
        verify(adapter).deleteSource(node,file.toString(),revision);assertThat(Files.exists(directory)).isTrue();
    }
}
