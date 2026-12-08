package com.unifiedmedia.cms.library.sidecar;

import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

@Component
public class AudiobookSidecarAssembler implements WorkSidecarAssembler {
    @Override
    public boolean supports(String mediaType) {
        return "AUDIO".equalsIgnoreCase(mediaType) || "AUDIOBOOK".equalsIgnoreCase(mediaType);
    }

    @Override
    public WorkSidecar assembleWork(WorkContext context) {
        var metadata = context.adoptedMetadata() == null ? Map.<String, Object>of() : context.adoptedMetadata();
        String title = text(metadata, "title");
        String summary = text(metadata, "summary");
        if (context.asset() != null) {
            if (title == null) title = SidecarModels.cleanText(context.asset().getTitle());
            if (summary == null) summary = SidecarModels.cleanText(context.asset().getSummary());
        }

        var credits = new ArrayList<SidecarModels.Credit>(2);
        String author = text(metadata, "author");
        String narrator = text(metadata, "narrator");
        if (author != null) credits.add(new SidecarModels.Credit(author, "AUTHOR"));
        if (narrator != null) credits.add(new SidecarModels.Credit(narrator, "NARRATOR"));

        String source = text(metadata, "source");
        if (source != null) source = source.toLowerCase(Locale.ROOT);
        String externalId = text(metadata, "externalId");
        String externalUrl = text(metadata, "sourceUrl");
        var externalIds = source != null && externalId != null ? Map.of(source, externalId) : null;
        var sourceUrls = source != null && externalUrl != null ? Map.of(source, externalUrl) : null;
        var artwork = SidecarModels.ArtworkSet.ofCover(context.coverFileName(), context.coverSha256());

        SidecarModels.AudioDetails audio = null;
        if (metadata.get("durationMillis") instanceof Number millis && millis.longValue() > 0) {
            long seconds = Math.round(millis.longValue() / 1000.0);
            if (seconds <= Integer.MAX_VALUE) audio = new SidecarModels.AudioDetails((int) seconds, null);
        }

        return new WorkSidecar(WorkSidecar.SCHEMA, WorkSidecar.CURRENT_VERSION, "AUDIO", SidecarModels.nowTimestamp(),
                title, null, null, null, summary, null, null, text(metadata, "publishedDate"), null, null,
                null, null, null, null, null, null, List.copyOf(credits), null, externalIds, sourceUrls, null,
                artwork, null, null, audio);
    }

    @Override
    public ItemSidecar assembleItem(ItemContext context) {
        var file = context.mediaFile();
        var fileRef = file == null ? null : new SidecarModels.FileRef(
                SidecarModels.cleanText(file.getMediaFormat()), file.getFileSize(), SidecarModels.cleanText(file.getContentHash()));
        return new ItemSidecar(ItemSidecar.SCHEMA, ItemSidecar.CURRENT_VERSION, SidecarModels.nowTimestamp(),
                SidecarModels.cleanText(context.edition()), context.group(), context.part(), null, null, null,
                null, null, null, null, null, fileRef, context.companions());
    }

    private static String text(Map<String, Object> metadata, String key) {
        return metadata.get(key) instanceof String value ? SidecarModels.cleanText(value) : null;
    }
}
