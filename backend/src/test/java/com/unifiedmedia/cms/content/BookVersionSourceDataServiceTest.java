package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.entity.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import com.unifiedmedia.cms.pipeline.sync.*;
import com.unifiedmedia.cms.repository.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.mockito.Mockito.*;

class BookVersionSourceDataServiceTest {
    private final MediaRatingSynchronizer ratings = mock(MediaRatingSynchronizer.class);
    private final MediaReviewSynchronizer reviews = mock(MediaReviewSynchronizer.class);
    private final AssetCharacterSynchronizer characters = mock(AssetCharacterSynchronizer.class);
    private final BookVersionSourceDataService service = new BookVersionSourceDataService(
            mock(MediaRatingRepository.class), mock(MediaReviewRepository.class),
            mock(AssetCharacterRepository.class), ratings, reviews, characters);

    @Test void firstRegistrationDoesNotBypassAutomationLock() {
        var owner = Asset.builder().automationLocked(true).build();
        service.initialize(owner, new BookWorkMetadata(), ResolvedMetadata.of(Map.of()));
        verifyNoInteractions(ratings, reviews, characters);
    }

    @Test void automaticRegistrationRespectsIndividualWorkFieldLocks() {
        var owner = Asset.builder().build();
        var metadata = new BookWorkMetadata();
        metadata.setLockedFields(Set.of("ratings", "characters"));
        service.initialize(owner, metadata, ResolvedMetadata.of(Map.of()));
        verifyNoInteractions(ratings, characters);
        verify(reviews).synchronize(any(AssetDraft.class), same(owner));
    }

    @Test void explicitManualAdoptionCanChangeLockedSourceFields() {
        var owner = Asset.builder().automationLocked(true).build();
        var metadata = new BookWorkMetadata();
        metadata.setLockedFields(Set.of("ratings", "reviews", "characters"));
        var draft = new AssetDraft();
        service.write(owner, metadata, draft, true);
        verify(ratings).synchronize(draft, owner);
        verify(reviews).synchronize(draft, owner);
        verify(characters).synchronize(draft, owner);
    }
}
