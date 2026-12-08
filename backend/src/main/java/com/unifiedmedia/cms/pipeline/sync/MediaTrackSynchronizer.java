package com.unifiedmedia.cms.pipeline.sync;

import com.unifiedmedia.cms.entity.Asset;
import com.unifiedmedia.cms.entity.MediaTrack;
import com.unifiedmedia.cms.pipeline.core.AssetDraft;
import com.unifiedmedia.cms.pipeline.payload.ChapterInfo;
import com.unifiedmedia.cms.repository.MediaTrackRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class MediaTrackSynchronizer implements AssetDataSynchronizer {

    private final MediaTrackRepository mediaTrackRepository;

    @Override
    public void synchronize(AssetDraft draft, Asset managedAsset) {
        List<ChapterInfo> pendingTracks = draft.getPendingTracks();
        if (pendingTracks.isEmpty()) return;

        UUID assetId = managedAsset.getId();

        // ★ 修复：先删除旧 tracks 再写入新的，避免重试时重复追加
        // （每次重跑 ChapterParserNode 都会产出完整的章节列表，不应追加到旧数据上）
        List<MediaTrack> existingTracks = mediaTrackRepository.findByAssetIdOrderByTrackIndexAsc(assetId);
        if (!existingTracks.isEmpty()) {
            mediaTrackRepository.deleteAll(existingTracks);
            log.info("[MediaTrackSynchronizer] Cleared {} existing tracks for asset {} before re-sync", existingTracks.size(), assetId);
        }

        List<MediaTrack> tracks = new java.util.ArrayList<>();
        for (int i = 0; i < pendingTracks.size(); i++) {
            ChapterInfo ch = pendingTracks.get(i);
            tracks.add(MediaTrack.builder()
                    .assetId(assetId)
                    .trackIndex(i + 1)
                    .title(ch.title())
                    .lineNumber(ch.lineNumber())
                    .build());
        }
        mediaTrackRepository.saveAll(tracks);
        draft.getPendingTracks().clear();
    }
}
