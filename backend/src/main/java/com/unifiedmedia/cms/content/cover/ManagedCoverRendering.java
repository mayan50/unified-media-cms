package com.unifiedmedia.cms.content.cover;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.util.UUID;

/** Managed resource acquisition is separate from the offline bitmap renderer. */
@Service @RequiredArgsConstructor
public class ManagedCoverRendering {
    private final BookCoverRenderer renderer;
    private final CoverBackgroundService backgrounds;
    public byte[] render(String title,String author,UUID version,CoverStyleSettings settings) {
        if (settings.backgroundId()==null) return renderer.render(title,author,version,settings);
        return renderer.render(title,author,version,settings,backgrounds.read(settings.backgroundId()));
    }
    public CoverStyleSettings effectiveOptions(UUID version,CoverStyleSettings settings) {
        return renderer.effectiveOptions(version,settings);
    }
}
