package com.unifiedmedia.cms.product;
import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class SelectedOrganizerInputsTest {
    final StorageNode node=StorageNode.builder().id(UUID.randomUUID()).providerType("LOCAL").name("fixture").build();
    VfsFile file(String path){return VfsFile.builder().remotePath(path).fileName(path.substring(path.lastIndexOf('/')+1)).format(MediaFormat.TXT).size(12L).lastModifiedTime(123L).build();}
    @Test void freezesOnlyExplicitFilesAndRoundTripsWithoutLocalCredentialOrContentFields(){
        var one=file("/books/a.txt");var two=file("/books/b.txt");
        var selected=SelectedOrganizerInputs.select(node,List.of(one,two),List.of(two.getRemotePath()),Set.of(MediaFormat.TXT));
        var frozen=SelectedOrganizerInputs.freeze(selected);assertThat(frozen).hasSize(1);
        assertThat(frozen.get(0)).containsOnlyKeys("path","name","format","size","modified");
        var restored=SelectedOrganizerInputs.restore(node,frozen);assertThat(restored).hasSize(1);
        assertThat(restored.get(0).getRemotePath()).isEqualTo("/books/b.txt");
        assertThat(restored.get(0).getStorageNodeId()).isEqualTo(node.getId());assertThat(restored.get(0).getLocalPath()).isNull();
    }
    @Test void rejectsEmptyDuplicateOutsideDirectoryUnsupportedAndMalformedSnapshots(){
        var existing=List.of(file("/books/a.txt"));
        for(var paths:List.<List<String>>of(List.of(),List.of("/books/a.txt","/books/a.txt"),List.of("/outside/a.txt"),List.of("/books/../a.txt")))
            assertThatThrownBy(()->SelectedOrganizerInputs.select(node,existing,paths,Set.of(MediaFormat.TXT))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->SelectedOrganizerInputs.select(node,existing,List.of("/books/a.txt"),Set.of(MediaFormat.EPUB))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->SelectedOrganizerInputs.restore(node,List.of(Map.of("path","/","name","root","format","TXT")))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->SelectedOrganizerInputs.restore(node,List.of(Map.of("path","/books/a.txt","name","a","format","UNKNOWN")))).isInstanceOf(IllegalStateException.class);
    }
}
