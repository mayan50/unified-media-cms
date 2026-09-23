package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.MediaTrack;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.payload.ChapterInfo;
import com.unifiedmedia.cms.repository.MediaTrackRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Component
@RequiredArgsConstructor
public class MediaTrackSynchronizer implements AssetDataSynchronizer {

    private final MediaTrackRepository mediaTrackRepository;

    @Override
    public void synchronize(AssetDraft draft, Asset managedAsset) {
        List<ChapterInfo> pendingTracks = draft.getPendingTracks();
        if (pendingTracks.isEmpty()) return;

        UUID assetId = managedAsset.getId();
        int startIndex = mediaTrackRepository.findByAssetIdOrderByTrackIndexAsc(assetId).size();

        List<MediaTrack> tracks = new java.util.ArrayList<>();
        for (int i = 0; i < pendingTracks.size(); i++) {
            ChapterInfo ch = pendingTracks.get(i);
            tracks.add(MediaTrack.builder()
                    .assetId(assetId)
                    .trackIndex(startIndex + i + 1)
                    .title(ch.title())
                    .build());
        }
        mediaTrackRepository.saveAll(tracks);
        draft.getPendingTracks().clear();
    }
}
