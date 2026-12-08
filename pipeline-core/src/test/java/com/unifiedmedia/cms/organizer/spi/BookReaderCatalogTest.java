package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import org.junit.jupiter.api.Test;
import java.util.List;
import java.util.Set;
import static org.junit.jupiter.api.Assertions.*;

class BookReaderCatalogTest {
    private BookReaderPlugin reader(MediaFormat format) {
        return new BookReaderPlugin() {
            public Set<MediaFormat> formats(){return Set.of(format);}
            public BookPluginSettings settings(){return new BookPluginSettings("reader",new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(List.of(),Set.of()));}
            public Result readBook(Input input){throw new AssertionError("Discovery must not read files");}
        };
    }
    @Test void selectsOnlyTheMatchingCapabilityWithFrozenOwnerAndVersion(){
        var txt=new BookReaderCatalog.Entry("text-reader","1.0",reader(MediaFormat.TXT));
        var epub=new BookReaderCatalog.Entry("epub-parser","2.0",reader(MediaFormat.EPUB));
        var catalog=new BookReaderCatalog(List.of(txt,epub));
        assertSame(txt,catalog.require(MediaFormat.TXT));
        assertSame(epub,catalog.require(MediaFormat.EPUB));
        assertThrows(IllegalArgumentException.class,()->catalog.require(MediaFormat.PDF));
        assertThrows(UnsupportedOperationException.class,()->catalog.formats().clear());
    }
    @Test void duplicateFormatOwnershipIsRejectedInsteadOfChoosingArbitrarily(){
        assertThrows(IllegalArgumentException.class,()->new BookReaderCatalog(List.of(
                new BookReaderCatalog.Entry("one","1",reader(MediaFormat.TXT)),
                new BookReaderCatalog.Entry("two","1",reader(MediaFormat.TXT)))));
    }
}
