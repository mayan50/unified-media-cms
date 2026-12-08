package com.unifiedmedia.cms.content.cover;

import org.junit.jupiter.api.Test;
import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

class BookCoverRendererTest {
    private final BookCoverRenderer renderer = CoverPluginFixture.renderer();
    private final UUID version = UUID.fromString("9c8c8bf7-c0e8-448b-9ec7-558f70fa4d80");

    @Test void rendersRealImageForEveryLayoutAndPalette() throws Exception {
        for (var layout : CoverStyleSettings.Layout.values()) {
            for (var palette : CoverStyleSettings.Palette.values()) {
                var bytes = renderer.render("A book title", "An author", version, new CoverStyleSettings(layout, palette));
                var image = ImageIO.read(new ByteArrayInputStream(bytes));
                assertNotNull(image);
                assertEquals(1200, image.getWidth());
                assertEquals(1680, image.getHeight());
                assertTrue(bytes.length < 2 * 1024 * 1024);
            }
        }
    }

    @Test void randomIsStableForVersionAndChangesWithText() {
        var settings = new CoverStyleSettings(CoverStyleSettings.Layout.RANDOM, CoverStyleSettings.Palette.RANDOM);
        var first = renderer.render("First", "Author", version, settings);
        assertArrayEquals(first, renderer.render("First", "Author", version, settings));
        assertFalse(java.util.Arrays.equals(first, renderer.render("Second", "Author", version, settings)));
    }

    @Test void chineseRendersOrReportsMissingFontInsteadOfMissingGlyphs() throws Exception {
        String title = "山海之间";
        boolean available = java.util.Arrays.stream(java.awt.GraphicsEnvironment.getLocalGraphicsEnvironment().getAllFonts())
                .anyMatch(font -> font.canDisplayUpTo(title + "林间著") < 0);
        if (available) {
            var result = renderer.render(title, "林间 著", version, CoverStyleSettings.defaults());
            assertNotNull(ImageIO.read(new ByteArrayInputStream(result)));
        } else {
            var error = assertThrows(IllegalStateException.class,
                    () -> renderer.render(title, "林间 著", version, CoverStyleSettings.defaults()));
            assertInstanceOf(BookImageGenerationFailure.class,error);
        }
    }

    @Test void invalidTextFailsWithoutEchoingIt() {
        String bad = "private-title\nsecret";
        var error = assertThrows(BookImageGenerationFailure.class,
                () -> renderer.render(bad, "", version, CoverStyleSettings.defaults()));
        assertFalse(error.getMessage().contains("private-title"));
        assertThrows(BookImageGenerationFailure.class,
                () -> renderer.render("a".repeat(1025), "", version, CoverStyleSettings.defaults()));
        assertThrows(BookImageGenerationFailure.class,
                () -> renderer.render(" ", "", version, CoverStyleSettings.defaults()));
    }

    @Test void topCenteredTitleAndNearbyRightAlignedAuthorHaveExpectedPositions() throws Exception {
        var options = new CoverStyleSettings(CoverStyleSettings.Layout.TOP_CENTER, CoverStyleSettings.Palette.INK);
        var titleOnly = ImageIO.read(new ByteArrayInputStream(renderer.render("A Book", "", version, options)));
        var withAuthor = ImageIO.read(new ByteArrayInputStream(renderer.render("A Book", "Author", version, options)));
        int[] title = bounds(titleOnly, null);
        int[] author = bounds(withAuthor, titleOnly);
        assertTrue(Math.abs((title[0] + title[2]) / 2 - 300) < 5, "Title must be centered");
        assertTrue(title[1] > 180 && title[3] < 300, "Title must be in the upper part");
        assertTrue(author[0] > 300 && author[2] >= 530 && author[2] < 540, "Author must align to the right inset");
        assertTrue(author[1] > title[3] && author[1] - title[3] < 120, "Author must follow the title, not sit at the bottom");
    }

    @Test void wrappedTitleMovesAuthorDownWithoutOverlappingOrClipping() throws Exception {
        var options = new CoverStyleSettings(CoverStyleSettings.Layout.TOP_CENTER, CoverStyleSettings.Palette.SAND);
        String title = "A longer book title that wraps onto several lines";
        var titleOnly = ImageIO.read(new ByteArrayInputStream(renderer.render(title, "", version, options)));
        var withAuthor = ImageIO.read(new ByteArrayInputStream(renderer.render(title, "Author", version, options)));
        int[] titleBox = bounds(titleOnly, null);
        int[] authorBox = bounds(withAuthor, titleOnly);
        assertTrue(titleBox[3] - titleBox[1] > 70);
        assertTrue(authorBox[1] > titleBox[3]);
        assertTrue(authorBox[3] < 790);
        assertTrue(titleBox[0] >= 60 && titleBox[2] < 540);
    }

    @Test void traditionalLayoutsCenterTheAuthorAndMinimalKeepsItNearTitle() throws Exception {
        for(var layout:java.util.List.of(CoverStyleSettings.Layout.CLASSIC,CoverStyleSettings.Layout.MINIMAL,CoverStyleSettings.Layout.FRAME)) {
            var settings=new CoverStyleSettings(layout,CoverStyleSettings.Palette.INK);
            var titleOnly=ImageIO.read(new ByteArrayInputStream(renderer.render("A Book","",version,settings)));
            var authorImage=ImageIO.read(new ByteArrayInputStream(renderer.render("A Book","Author",version,settings)));
            var authorBox=bounds(authorImage,titleOnly);
            assertTrue(Math.abs((authorBox[0]+authorBox[2])/2-300)<5,"Author should follow the cover's centered axis");
            if(layout==CoverStyleSettings.Layout.MINIMAL) {
                var titleBox=bounds(titleOnly,null);
                assertTrue(authorBox[1]>titleBox[3] && authorBox[1]-titleBox[3]<120);
            }
        }
    }

    private static int[] bounds(java.awt.image.BufferedImage image, java.awt.image.BufferedImage reference) {
        int[] box = {image.getWidth(), image.getHeight(), -1, -1};
        int background = image.getRGB(0, 0);
        for (int y = 0; y < image.getHeight(); y++) for (int x = 0; x < image.getWidth(); x++) {
            int expected = reference == null ? background : reference.getRGB(x, y);
            if (image.getRGB(x, y) != expected) {
                box[0] = Math.min(box[0], x); box[1] = Math.min(box[1], y);
                box[2] = Math.max(box[2], x); box[3] = Math.max(box[3], y);
            }
        }
        assertTrue(box[2] >= 0, "Expected visible text");
        // Assertions below use the original 600 x 840 layout coordinate system.
        for(int i=0;i<box.length;i++)box[i]/=2;
        return box;
    }

    @Test void inheritanceUsesCurrentGlobalAndExplicitOverrideWins() {
        var global = new CoverStyleSettings(CoverStyleSettings.Layout.FRAME, CoverStyleSettings.Palette.FOREST);
        assertSame(global, CoverStyleSettings.effective(global, null));
        var override = CoverStyleSettings.defaults();
        assertSame(override, CoverStyleSettings.effective(global, override));
        assertThrows(NullPointerException.class, () -> new CoverStyleSettings(null, global.palette()));
    }

    @Test void normalizedBackgroundRendersWithExistingTextLayoutAndStableRandom() throws Exception {
        var prepared = background(java.awt.Color.BLUE);
        var settings = new CoverStyleSettings(CoverStyleSettings.Layout.RANDOM, CoverStyleSettings.Palette.RANDOM);
        byte[] original = prepared.png();
        byte[] first = renderer.render("A Book", "Author", version, settings, prepared);
        assertArrayEquals(first, renderer.render("A Book", "Author", version, settings, prepared));
        assertArrayEquals(original, prepared.png());
        var image = ImageIO.read(new ByteArrayInputStream(first));
        assertEquals(java.awt.Color.BLUE.getRGB(), image.getRGB(0, 0));
        assertFalse(java.util.Arrays.equals(first, renderer.render("A Book", "", version, settings, prepared)));
        assertFalse(java.util.Arrays.equals(first, renderer.render("A Book", "Author", version, settings)));
    }

    @Test void transparentBackgroundDoesNotChangeDefaultCover() throws Exception {
        var prepared = background(new java.awt.Color(0, 0, 0, 0));
        for (var layout : CoverStyleSettings.Layout.values()) {
            var settings = new CoverStyleSettings(layout, CoverStyleSettings.Palette.INK);
            assertArrayEquals(renderer.render("A Book", "Author", version, settings),
                    renderer.render("A Book", "Author", version, settings, prepared));
        }
    }

    @Test void corruptBackgroundDoesNotSilentlyFallBackToPlainCover() throws Exception {
        var prepared = background(java.awt.Color.BLUE);
        byte[] altered = prepared.png(); altered[altered.length - 1] ^= 1;
        var corrupt = new CoverBackgroundCodec.Prepared(altered, prepared.hash(), 80, 50);
        assertThrows(IllegalArgumentException.class,
                () -> renderer.render("A Book", "Author", version, CoverStyleSettings.defaults(), corrupt));
    }

    private static CoverBackgroundCodec.Prepared background(java.awt.Color color) throws Exception {
        var image = new java.awt.image.BufferedImage(80, 50, java.awt.image.BufferedImage.TYPE_INT_ARGB);
        var graphics = image.createGraphics();
        try { graphics.setColor(color); graphics.fillRect(0, 0, 80, 50); }
        finally { graphics.dispose(); }
        var bytes = new java.io.ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", bytes));
        image.flush();
        return CoverBackgroundCodec.prepare(new ByteArrayInputStream(bytes.toByteArray()));
    }
}
