package com.unifiedmedia.cms.content;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.nio.file.Files;
import java.nio.file.Path;
import static org.junit.jupiter.api.Assertions.*;

class CoverImageDimensionsTest {
    @TempDir Path directory;

    @Test void readsActualPngHeader() throws Exception {
        Path file=directory.resolve("cover.png");
        ImageIO.write(new BufferedImage(600,840,BufferedImage.TYPE_INT_RGB),"png",file.toFile());
        var dimensions=CoverImageDimensions.inspect(file).orElseThrow();
        assertEquals(600,dimensions.width());
        assertEquals(840,dimensions.height());
        assertEquals(504000L,dimensions.pixels());
        assertEquals(600.0/840,dimensions.aspectRatio());
    }

    @Test void unknownCodecDoesNotInventDimensions() throws Exception {
        Path file=directory.resolve("unknown.bin");
        Files.writeString(file,"not an image");
        assertTrue(CoverImageDimensions.inspect(file).isEmpty());
    }

    @Test void malformedKnownImageFailsWithSafeMessage() throws Exception {
        Path file=directory.resolve("private-image.png");
        Files.write(file,new byte[]{(byte)137,80,78,71,13,10,26,10});
        var failure=assertThrows(IllegalArgumentException.class,()->CoverImageDimensions.inspect(file));
        assertFalse(failure.getMessage().contains(directory.toString()));
        assertNull(failure.getCause());
    }

    @Test void pixelCountDoesNotOverflowInt() {
        assertEquals(2500000000L,new CoverImageDimensions(50000,50000).pixels());
    }

    @Test void invalidDimensionsRejected() {
        assertThrows(IllegalArgumentException.class,()->new CoverImageDimensions(0,10));
        assertThrows(IllegalArgumentException.class,()->new CoverImageDimensions(10,-1));
    }
}
