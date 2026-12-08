package com.unifiedmedia.cms.pipeline.executor.handlers;

import com.unifiedmedia.cms.entity.AssetFile;
import com.unifiedmedia.cms.pipeline.core.AssetRole;
import com.unifiedmedia.cms.pipeline.core.MediaCategory;
import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import com.unifiedmedia.cms.pipeline.executor.PublicationOwner;
import com.unifiedmedia.cms.pipeline.core.TargetEntityType;
import com.unifiedmedia.cms.pipeline.core.VfsFile;
import com.unifiedmedia.cms.pipeline.core.VfsSaveCommand;
import com.unifiedmedia.cms.repository.AssetFileRepository;
import com.unifiedmedia.cms.repository.StorageNodeRepository;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class AssetFileDbHandlerRedactionTest {

    @Test
    void httpSourcePersistenceUsesOnlySafeDisplaySummary() {
        AssetFileRepository files = mock(AssetFileRepository.class);
        AssetFileDbHandler handler = new AssetFileDbHandler(files, mock(StorageNodeRepository.class),
                mock(com.unifiedmedia.cms.repository.AssetRepository.class),
                mock(com.unifiedmedia.cms.repository.AssetContentVersionRepository.class),
                mock(com.unifiedmedia.cms.content.BookConversionRefreshQueue.class));
        String source = "https://images.example.test/private/cover.png?token=do-not-store";
        PublicationOwner context = new PublicationOwner(UUID.randomUUID(),null,null,null,java.util.Set.of());
        VfsSaveCommand cmd = VfsSaveCommand.fromUri(source, MediaCategory.IMAGE, AssetRole.ORIGINAL_SOURCE,
                TargetEntityType.ASSET_FILE, "cover.png");
        VfsFile saved = VfsFile.builder().storageNodeId(UUID.randomUUID()).remotePath("planned/cover.png")
                .fileName("cover.png").size(7L).format(MediaFormat.PNG).mimeType("image/png").build();

        handler.savePublication(cmd, saved, context);

        ArgumentCaptor<AssetFile> captured = ArgumentCaptor.forClass(AssetFile.class);
        verify(files).save(captured.capture());
        assertThat(captured.getValue().getMediaDetails())
                .containsEntry("source", "https://images.example.test/…")
                .doesNotContainValue(source)
                .doesNotContainValue("token=do-not-store");
    }
}
