package com.unifiedmedia.cms.service;

import com.unifiedmedia.cms.entity.StorageNode;
import com.unifiedmedia.cms.pipeline.core.StorageAdapter;
import com.unifiedmedia.cms.pipeline.storage.StorageAdapterRegistry;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class VfsUriIndependentPathTest {
    private final StorageNodeRepository repository = mock(StorageNodeRepository.class);
    private final StorageAdapter adapter = mock(StorageAdapter.class);
    private VfsUriResolverImpl resolver(String provider) {
        when(adapter.supports()).thenReturn(provider);
        return new VfsUriResolverImpl(repository, new StorageAdapterRegistry(List.of(adapter)));
    }
    @Test void localAbsoluteAddressSurvivesSerializationWithoutWorkingDirectory() {
        var resolver = resolver("LOCAL");
        UUID id = UUID.randomUUID();
        var node = StorageNode.builder().id(id).providerType("LOCAL").build();
        when(repository.findById(id)).thenReturn(Optional.of(node));
        var file = resolver.resolve("local://" + id + "//AAA/DDD/a+%20.txt");
        assertThat(file.getRemotePath()).isEqualTo("/AAA/DDD/a+%20.txt");
        assertThat(file.getLocalPath()).isEqualTo(file.getRemotePath());
        assertThat(resolver.resolve("local://" + id + "/a.txt")).isNull();
        assertThat(resolver.resolve("webdav://" + id + "/a.txt")).isNull();
        assertThat(resolver.resolve("local://" + id + "//AAA/../a.txt")).isNull();
    }
    @Test void remoteExistsUsesAdapterNotCoincidentLocalFile() {
        var resolver = resolver("WEBDAV");
        UUID id = UUID.randomUUID();
        var node = StorageNode.builder().id(id).providerType("WEBDAV").build();
        when(repository.findById(id)).thenReturn(Optional.of(node));
        when(adapter.exists(node, "/books/a.txt")).thenReturn(true);
        String uri = "webdav://" + id + "//books/a.txt";
        assertThat(resolver.resolve(uri).getLocalPath()).isNull();
        assertThat(resolver.exists(uri)).isTrue();
        verify(adapter).exists(node, "/books/a.txt");
    }
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings = {"cloud115", "ClOuD115", "CLOUD115"})
    void uriSchemeResolvesToCanonicalPluginType(String scheme) {
        var resolver = resolver("CLOUD115");
        UUID id = UUID.randomUUID();
        var node = StorageNode.builder().id(id).providerType("CLOUD115").build();
        when(repository.findById(id)).thenReturn(Optional.of(node));
        var file = resolver.resolve(scheme + "://" + id + "//12/34/56");
        assertThat(file.getProviderType()).isEqualTo("CLOUD115");
        assertThat(file.getRemotePath()).isEqualTo("/12/34/56");
        assertThat(file.getLocalPath()).isNull();
        assertThat(resolver.resolve("webdav://" + id + "//12/34/56")).isNull();
    }
}
