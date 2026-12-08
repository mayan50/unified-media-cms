package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc;

import com.unifiedmedia.cms.organizer.spi.BookMetadataPlugin;
import com.unifiedmedia.cms.pipeline.spi.MetadataLookupCache;
import com.unifiedmedia.cms.pipeline.spi.PipelineResolvedSecret;
import org.junit.jupiter.api.Test;
import java.util.concurrent.CancellationException;
import static org.junit.jupiter.api.Assertions.*;

class JjwxcMetadataPluginTest {
    @Test void cancellationBeforeLookupDoesNotAcquireCredentials() {
        var input = new BookMetadataPlugin.Input("作品", null, null, null, MetadataLookupCache.none(),
                () -> { throw new AssertionError("Credentials must not be acquired"); },
                () -> { throw new CancellationException(); });
        assertThrows(CancellationException.class, () -> new JjwxcMetadataPlugin().lookup(input));
    }

    @Test void invalidLookupClosesCredentialAndClearsItsTemporaryCopy() {
        var secret = new TestSecret();
        var input = new BookMetadataPlugin.Input(null, null, null, null, MetadataLookupCache.none(),
                () -> secret, () -> {});
        assertThrows(IllegalArgumentException.class, () -> new JjwxcMetadataPlugin().lookup(input));
        assertTrue(secret.closed);
        assertArrayEquals(new byte[3], secret.copy);
    }

    private static final class TestSecret implements PipelineResolvedSecret {
        private final byte[] copy = {65, 66, 67};
        private boolean closed;
        @Override public byte[] copyBytes() { return copy; }
        @Override public boolean isClosed() { return closed; }
        @Override public void close() { closed = true; }
    }
}
