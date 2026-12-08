package com.unifiedmedia.cms.pipeline.mapper;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import java.util.HashSet;
import java.util.Set;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.mock;

class ManualMetadataWriteTest {
    private final AssetDraftMapper assets=new AssetDraftMapper(
            mock(com.unifiedmedia.cms.repository.CreatorRepository.class),mock(com.unifiedmedia.cms.repository.AssetCreatorRepository.class),
            mock(com.unifiedmedia.cms.repository.MediaTrackRepository.class),mock(com.unifiedmedia.cms.repository.MediaReviewRepository.class),
            mock(com.unifiedmedia.cms.repository.MediaRatingRepository.class),mock(com.unifiedmedia.cms.repository.AssetCharacterRepository.class));
    private final MediaDetailDraftMapper details=new MediaDetailDraftMapper();

    @Test void humanCanChangeLockedValuesButAutomaticMapperStillCannot() {
        var entity=Asset.builder().title("old title").summary("old summary").automationLocked(true)
                .lockedFields(new HashSet<>(Set.of("title","summary"))).build();
        var manual=new AssetDraft();manual.setTitle("new title");manual.setSummary("new summary");
        assets.mergeManualDraftToEntity(manual,entity);
        assertThat(entity.getTitle()).isEqualTo("new title");assertThat(entity.getSummary()).isEqualTo("new summary");
        assertThat(entity.getLockedFields()).containsExactlyInAnyOrder("title","summary");assertThat(entity.getAutomationLocked()).isTrue();
        var automatic=new AssetDraft();automatic.setTitle("automatic title");automatic.setSummary("automatic summary");
        assets.mergeDraftToEntity(automatic,entity);
        assertThat(entity.getTitle()).isEqualTo("new title");assertThat(entity.getSummary()).isEqualTo("new summary");
    }

    @Test void manualPublicationWritePreservesLocksAndAbsentValues() {
        var entity=BookDetail.builder().publisher("old publisher").language("zh").pages(123)
                .lockedFields(new HashSet<>(Set.of("publisher","language"))).build();
        var draft=new BookDetailDraft();draft.setPublisher("new publisher");draft.setLanguage("en");draft.setPublishedDate("2026-10");
        details.mergeManualDraftToEntity(draft,entity);
        assertThat(entity.getPublisher()).isEqualTo("new publisher");assertThat(entity.getLanguage()).isEqualTo("en");
        assertThat(entity.getPages()).isEqualTo(123);assertThat(entity.getExtraData()).containsEntry("publishedDateText","2026-10");
        assertThat(entity.getLockedFields()).containsExactlyInAnyOrder("publisher","language");
        var automatic=new BookDetailDraft();automatic.setPublisher("automatic publisher");
        details.mergeDraftToEntity(automatic,entity);assertThat(entity.getPublisher()).isEqualTo("new publisher");
    }
}
