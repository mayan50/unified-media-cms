package com.unifiedmedia.cms.plugins.textcover;

import com.unifiedmedia.cms.pipeline.spi.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class TextCoverNodeTest {
    @Test void declaredChoicesMatchEveryRenderableValue() {
        var fields=plugin.configuration().stream().collect(java.util.stream.Collectors.toMap(com.unifiedmedia.cms.pipeline.core.ConfigFieldDef::key,f->f));
        for(var choice:CoverStyleSettings.Layout.values())assertTrue(fields.get("coverLayout").options().contains(choice.name()));
        for(var choice:CoverStyleSettings.Composition.values())assertTrue(fields.get("coverComposition").options().contains(choice.name()));
        for(var choice:CoverStyleSettings.Decoration.values())assertTrue(fields.get("coverDecoration").options().contains(choice.name()));
        for(var choice:CoverStyleSettings.Typeface.values()) {
            assertTrue(fields.get("coverTitleFont").options().contains(choice.name()));
            assertTrue(fields.get("coverAuthorFont").options().contains(choice.name()));
        }
    }
    @Test void independentLayersRenderFreezeAndKeepLegacyParameters() throws Exception {
        var old=Map.<String,Object>of("coverLayout","FRAME","coverPalette","INK");
        var blank=new HashMap<String,Object>(old);blank.put("coverComposition","");blank.put("coverDecoration","");
        assertEquals(plugin.effectiveParameters(seed,old),plugin.effectiveParameters(seed,blank));
        assertArrayEquals(render(old),render(blank));
        var random=Map.<String,Object>of("coverLayout","RANDOM","coverPalette","RANDOM","coverComposition","RANDOM","coverDecoration","RANDOM");
        var frozen=plugin.effectiveParameters(seed,random);
        assertFalse(frozen.containsValue("RANDOM"));assertEquals(frozen,plugin.effectiveParameters(UUID.randomUUID(),frozen));
        assertArrayEquals(render(random),render(frozen));
        assertThrows(IllegalArgumentException.class,()->plugin.validateConfiguration(Map.of("coverComposition","UNKNOWN")));
        assertThrows(IllegalArgumentException.class,()->plugin.validateConfiguration(Map.of("coverDecoration","UNKNOWN")));
        // Pairwise coverage: every layout meets every composition and every accent;
        // avoids a full Cartesian render for each added independent choice.
        var accents=CoverStyleSettings.Decoration.values();
        for(var layout:CoverStyleSettings.Layout.values())for(var composition:CoverStyleSettings.Composition.values()) {
            var decoration=accents[(layout.ordinal()+composition.ordinal())%accents.length];
            var parameters=Map.<String,Object>of("coverLayout",layout.name(),"coverPalette","ROSE_CREAM","coverComposition",composition.name(),"coverDecoration",decoration.name());
            assertNotNull(plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request("山海之间与旅人重逢的漫长故事","林间 著",seed,parameters,null)));
        }
    }
    private byte[] render(Map<String,Object> values) {
        return plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request("山海之间","林间 著",seed,values,null)).png();
    }
    @Test void twelveTypographyChoicesAreDistinctWithoutDecorations() throws Exception {
        var hashes=new HashSet<Integer>();
        var sheet=new java.awt.image.BufferedImage(1200,900,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var g=sheet.createGraphics();int index=0;
        for(var layout:CoverStyleSettings.Layout.values()) {
            if(layout==CoverStyleSettings.Layout.RANDOM)continue;
            var values=Map.<String,Object>of("coverLayout",layout.name(),"coverPalette","ROSE_CREAM","coverComposition","PLAIN","coverDecoration","NONE");
            var bytes=render(values);
            assertTrue(hashes.add(Arrays.hashCode(bytes)),layout.name()+" must retain its own typography");
            var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(bytes));
            g.drawImage(image,(index%6)*200,(index/6)*300,200,280,null);image.flush();
            g.setColor(java.awt.Color.WHITE);g.drawString(layout.name(),(index%6)*200+8,(index/6)*300+294);index++;
        }
        assertEquals(17,hashes.size());g.dispose();
        String path=System.getProperty("cover.typography.preview");
        if(path!=null)javax.imageio.ImageIO.write(sheet,"png",new java.io.File(path));sheet.flush();
    }
    @Test void newCompositionsAreDistinctAndCreateVisualSheet() throws Exception {
        var sheet=new java.awt.image.BufferedImage(14*200,2*300,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var canvas=sheet.createGraphics();var hashes=new HashSet<Integer>();int index=0;
        String[] palettes={"NAVY_COPPER","GREEN_GOLD","ROSE_CREAM","IVORY_RED","DUST_BLUE","SAGE_CLAY","MIDNIGHT_BLUE","CLAY_SAND"};
        for(var composition:CoverStyleSettings.Composition.values()) {
            if(composition.name().equals("RANDOM"))continue;
            var values=new HashMap<String,Object>(Map.of("coverLayout","MINIMAL","coverPalette","NAVY_COPPER","coverComposition",composition.name(),"coverDecoration","NONE"));
            assertTrue(hashes.add(Arrays.hashCode(render(values))),composition.name());
            for(int row=0;row<2;row++) {
                values.put("coverPalette",row==0?palettes[index%palettes.length]:"ROSE_CREAM");
                values.put("coverDecoration",row==0?"NONE":"CORNERS");
                var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(render(values)));
                canvas.drawImage(image,index*200,row*300,200,280,null);image.flush();
                canvas.setColor(java.awt.Color.WHITE);canvas.drawString(composition.name(),index*200+8,row*300+294);
            }
            index++;
        }
        canvas.dispose();String path=System.getProperty("cover.layers.preview");
        if(path!=null)javax.imageio.ImageIO.write(sheet,"png",new java.io.File(path));sheet.flush();
    }
    @Test void bundledFontsAreDistinctAndFrozen() throws Exception {
        var hashes=new HashSet<Integer>();
        var sheet=new java.awt.image.BufferedImage(6*200,3*300,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var canvas=sheet.createGraphics();int index=0;
        for(String font:List.of("SANS","SERIF","WENKAI","MASHAN","XIAOWEI","HUANGYOU","SMILEY","KUAILE","BUBBLES","GLITCH","PIXEL","BUNGEE","MAIYUAN","YOZAI")){
            var parameters=Map.<String,Object>of("coverLayout","TITLE_LEFT","coverPalette","PAPER","coverComposition","QUIET_CIRCLES","coverDecoration","SINGLE","coverTitleFont",font,"coverAuthorFont","SERIF");
            var frozen=plugin.effectiveParameters(seed,parameters);
            assertEquals(font,frozen.get("coverTitleFont"));assertEquals("SERIF",frozen.get("coverAuthorFont"));
            assertArrayEquals(render(parameters),render(frozen));
            boolean latin=List.of("BUBBLES","GLITCH","PIXEL","BUNGEE").contains(font);
            String title=latin?"Cloud Atlas":"山海之间";
            var face=CoverFonts.font(CoverStyleSettings.Typeface.valueOf(font),title,java.awt.Font.PLAIN,36);
            assertTrue(face.canDisplayUpTo(title)<0,font);
            var result=plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request(title,latin?"A. Writer":"林间 著",seed,parameters,null));
            assertTrue(hashes.add(Arrays.hashCode(result.png())),font+" must produce distinct glyphs");
            var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(result.png()));
            canvas.drawImage(image,(index%6)*200,(index/6)*300,200,280,null);image.flush();
            canvas.setColor(java.awt.Color.WHITE);canvas.drawString(font,(index%6)*200+8,(index/6)*300+294);index++;
        }
        canvas.dispose();String path=System.getProperty("cover.fonts.preview");
        if(path!=null)javax.imageio.ImageIO.write(sheet,"png",new java.io.File(path));sheet.flush();
    }
    @Test void latinDisplayFontsRetainLatinStyleInMixedChineseText() {
        var image=new java.awt.image.BufferedImage(1200,200,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var g=image.createGraphics();
        for(var face:List.of(CoverStyleSettings.Typeface.BUBBLES,CoverStyleSettings.Typeface.GLITCH,CoverStyleSettings.Typeface.PIXEL,CoverStyleSettings.Typeface.BUNGEE)) {
            var latin=CoverFonts.font(face,"Cloud",java.awt.Font.PLAIN,36);
            assertEquals(latin,CoverFonts.font(face,"Cloud山海",java.awt.Font.PLAIN,36));
            g.setFont(latin);int mixed=CoverFonts.metrics(g).stringWidth("Cloud山海");
            int english=g.getFontMetrics().stringWidth("Cloud");
            assertEquals(List.of("Cloud","Atlas"),CoverFonts.wrap("Cloud Atlas",CoverFonts.metrics(g),Math.max(english,g.getFontMetrics().stringWidth("Atlas"))+1));
            g.setFont(CoverFonts.font(CoverStyleSettings.Typeface.SANS,"山海",java.awt.Font.PLAIN,36));
            assertEquals(english+g.getFontMetrics().stringWidth("山海"),mixed,2);
            g.setFont(latin);CoverFonts.draw(g,"Cloud山海",20,100);
        }
        g.dispose();image.flush();
    }
    @Test void verticalPairKeepsBothTextsUprightInsideSeparateColumns() throws Exception {
        for(String layout:List.of("VERTICAL_LEFT","VERTICAL_RIGHT")) {
            var values=Map.<String,Object>of("coverLayout",layout,"coverPalette","PAPER","coverTitleFont","MASHAN","coverAuthorFont","XIAOWEI");
            var frozen=plugin.effectiveParameters(seed,values);
            assertEquals(layout,frozen.get("coverLayout"));
            assertArrayEquals(render(values),render(frozen));
            var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(render(values)));
            int paper=image.getRGB(0,0),left=0,right=0;
            for(int y=0;y<image.getHeight();y++)for(int x=0;x<image.getWidth();x++)if(image.getRGB(x,y)!=paper){
                assertTrue(x>=160&&x<=1040&&y>=280&&y<=1460,"vertical glyph outside safe bounds");
                if(x<600)left++;else right++;
            }
            assertTrue(left>100&&right>100);
            assertTrue(layout.equals("VERTICAL_LEFT")?left>right:right>left,"title and author must occupy opposite sides");
            String path=System.getProperty("cover.vertical.preview");
            if(path!=null)javax.imageio.ImageIO.write(image,"png",new java.io.File(path+"-"+layout+".png"));
            image.flush();
        }
    }
    final TextCoverImagePlugin plugin=new TextCoverImagePlugin();
    final UUID seed=UUID.fromString("9c8c8bf7-c0e8-448b-9ec7-558f70fa4d80");
    @Test void realPixelsForEveryStyleAndPalette()throws Exception{
        assertEquals("extension.text-cover.generate",plugin.declaration().id());
        for(var layout:CoverStyleSettings.Layout.values())for(var palette:CoverStyleSettings.Palette.values()){
            var parameters=Map.<String,Object>of("coverLayout",layout.name(),"coverPalette",palette.name());
            var result=plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request("A Book","Author",seed,parameters,null));
            var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(result.png()));
            assertEquals(1200,image.getWidth());assertEquals(1680,image.getHeight());image.flush();
            assertArrayEquals(result.png(),plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request("A Book","Author",seed,parameters,null)).png());
        }
    }
    @Test void stableRandomStoresActualValuesAndRetainsBackground(){
        var parameters=Map.<String,Object>of("coverLayout","RANDOM","coverPalette","RANDOM","coverBackgroundId",UUID.randomUUID().toString());
        var actual=plugin.effectiveParameters(seed,parameters);
        assertNotEquals("RANDOM",actual.get("coverLayout"));assertNotEquals("RANDOM",actual.get("coverPalette"));
        assertEquals(parameters.get("coverBackgroundId"),actual.get("coverBackgroundId"));
        assertEquals(actual,plugin.effectiveParameters(seed,actual));
    }
    @Test void badConfigurationCannotRender(){
        assertThrows(IllegalArgumentException.class,()->plugin.validateConfiguration(Map.of("coverLayout","UNKNOWN")));
        assertThrows(IllegalArgumentException.class,()->plugin.validateConfiguration(Map.of("unknown","value")));
        assertThrows(IllegalArgumentException.class,()->plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request(" ","Author",seed,Map.of(),null)));
    }
    @Test void accentIsRenderedAndLegacyPaletteKeepsOriginalDecoration() throws Exception {
        var expected=Map.of("INK",0xf1e8d0,"CORAL",0xfff0c7,"PURPLE_GOLD",0xe2b55e,"NAVY_CYAN",0x3ee0cd,"GRAPHITE_YELLOW",0xf5c842);
        for(var entry:expected.entrySet()){
            var result=plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request(
                    "山海之间","林间",seed,Map.of("coverLayout","BOOKMARK","coverPalette",entry.getKey()),null));
            var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(result.png()));
            assertEquals(entry.getValue().intValue(),image.getRGB(80,400)&0xffffff);
            image.flush();
        }
    }
    @Test void longTitlesFitEveryTemplateAndOverflowIsReported() {
        for(var layout:CoverStyleSettings.Layout.values()){
            var parameters=Map.<String,Object>of("coverLayout",layout.name(),"coverPalette","PAPER");
            assertNotNull(plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request(
                    "山海之间与旅人重逢的漫长故事","林间 著",seed,parameters,null)),layout.name());
            assertThrows(IllegalArgumentException.class,()->plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request(
                    "山".repeat(1025),"林间",seed,parameters,null)));
        }
    }
    @Test void chineseTemplatesRenderAndLegacyBackgroundRemainsSupported() throws Exception {
        var old=new java.awt.image.BufferedImage(600,840,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var bytes=new java.io.ByteArrayOutputStream();javax.imageio.ImageIO.write(old,"png",bytes);old.flush();
        var hashes=new HashSet<Integer>();
        var sheet=new java.awt.image.BufferedImage(6*240,3*376,java.awt.image.BufferedImage.TYPE_INT_RGB);
        var canvas=sheet.createGraphics();
        int index=0;
        for(var layout:CoverStyleSettings.Layout.values()) {
            if(layout==CoverStyleSettings.Layout.RANDOM)continue;
            var parameters=Map.<String,Object>of("coverLayout",layout.name(),"coverPalette","SAND");
            var result=plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request("山海之间","林间 著",seed,parameters,null));
            assertTrue(hashes.add(Arrays.hashCode(result.png())),"Every template must have a different composition");
            var image=javax.imageio.ImageIO.read(new java.io.ByteArrayInputStream(result.png()));
            canvas.drawImage(image,(index%6)*240,(index/6)*376,240,336,null);image.flush();
            canvas.setColor(java.awt.Color.WHITE);canvas.drawString(layout.name(),(index%6)*240+10,(index/6)*376+360);index++;
            assertNotNull(plugin.render(new com.unifiedmedia.cms.organizer.spi.BookImageRendering.Request("A Book","Author",seed,parameters,bytes.toByteArray())));
        }
        canvas.dispose();
        String preview=System.getProperty("cover.test.preview");
        if(preview!=null)javax.imageio.ImageIO.write(sheet,"png",new java.io.File(preview));
        sheet.flush();
    }
}
