package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class BookFragmentOwnershipTest {
    @Test void knownForeignBodyOwnerIsNotSilentlyMoved() {
        var jdbc=mock(JdbcTemplate.class);var assets=mock(AssetRepository.class);var versions=mock(AssetContentVersionRepository.class);var ordinary=mock(BookInputOwnership.class);
        var owner=UUID.randomUUID();when(jdbc.queryForList(anyString(),eq(UUID.class),eq("cohort"),eq("cohort"))).thenReturn(List.of(owner));
        when(versions.findOwnersBySourceHash("a".repeat(64))).thenReturn(List.of(UUID.randomUUID()));
        var service=new BookFragmentOwnership(jdbc,assets,versions,ordinary);
        var file=VfsFile.builder().contentHash("a".repeat(64)).build();
        var part=new ConfirmedFragments.Part("cohort","title","/part.txt","a".repeat(64),2,"PART",List.of(1,2));
        assertThatThrownBy(()->service.resolve(file,part)).hasMessageContaining("另一已保存作品");verifyNoInteractions(ordinary,assets);
    }
    @Test void freshPartUsesConfirmedOwnerWhileFirstPartUsesOrdinaryVerifiedOwnership() {
        var jdbc=mock(JdbcTemplate.class);var assets=mock(AssetRepository.class);var versions=mock(AssetContentVersionRepository.class);var ordinary=mock(BookInputOwnership.class);
        var owner=Asset.builder().id(UUID.randomUUID()).build();var file=VfsFile.builder().contentHash("a".repeat(64)).build();
        var part=new ConfirmedFragments.Part("cohort","title","/part.txt","a".repeat(64),2,"PART",List.of(1,2));
        var service=new BookFragmentOwnership(jdbc,assets,versions,ordinary);
        when(jdbc.queryForList(anyString(),eq(UUID.class),eq("cohort"),eq("cohort"))).thenReturn(List.of());when(ordinary.resolve(file)).thenReturn(owner);
        assertThat(service.resolve(file,part)).isSameAs(owner);
        when(jdbc.queryForList(anyString(),eq(UUID.class),eq("cohort"),eq("cohort"))).thenReturn(List.of(owner.getId()));when(assets.lockContentOwner(owner.getId())).thenReturn(Optional.of(owner));
        assertThat(service.resolve(file,part)).isSameAs(owner);verify(ordinary,times(1)).resolve(file);verify(assets).lockContentOwner(owner.getId());
    }
}
