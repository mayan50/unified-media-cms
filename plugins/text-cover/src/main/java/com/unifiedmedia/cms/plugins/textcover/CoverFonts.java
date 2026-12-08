package com.unifiedmedia.cms.plugins.textcover;

import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.text.AttributedString;
import java.text.BreakIterator;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/** Bundled OFL fonts: identical on preview and offline output. */
final class CoverFonts {
    private static final ConcurrentHashMap<CoverStyleSettings.Typeface,Font> FONTS=new ConcurrentHashMap<>();
    static Font font(CoverStyleSettings.Typeface face,String text,int style,int size) {
        if(face==null||face==CoverStyleSettings.Typeface.AUTO)return BookCoverRenderer.font(text,style,size);
        Font base=FONTS.computeIfAbsent(face,key->{
            String file=switch(key){case SANS->"NotoSansSC.ttf";case SERIF->"NotoSerifSC.ttf";case WENKAI->"LXGWWenKai.ttf";case MASHAN->"MaShanZheng-Regular.ttf";case XIAOWEI->"ZCOOLXiaoWei-Regular.ttf";case HUANGYOU->"ZCOOLQingKeHuangYou-Regular.ttf";case SMILEY->"SmileySans-Oblique.ttf";case KUAILE->"ZCOOLKuaiLe-Regular.ttf";case BUBBLES->"RubikBubbles-Regular.ttf";case GLITCH->"RubikGlitch-Regular.ttf";case PIXEL->"PressStart2P-Regular.ttf";case BUNGEE->"BungeeShade-Regular.ttf";case MAIYUAN->"KNMaiyuan-Regular.ttf";case YOZAI->"Yozai-Regular.ttf";default->throw new IllegalArgumentException();};
            try(var stream=CoverFonts.class.getResourceAsStream("/fonts/"+file)){
                if(stream==null)throw new IllegalStateException("封面字体尚未安装："+key);
                return Font.createFont(Font.TRUETYPE_FONT,stream);
            }catch(Exception error){throw new IllegalStateException("无法读取封面字体："+key,error);}
        });
        return base.deriveFont(style,(float)size);
    }

    /** Retain the selected face for supported glyphs; fall back only for missing ones. */
    private static TextLayout layout(Graphics2D g,String text) {
        var attributed=new AttributedString(text);
        var selected=g.getFont();
        attributed.addAttribute(TextAttribute.FONT,selected);
        for(int i=0;i<text.length();) {
            int point=text.codePointAt(i),end=i+Character.charCount(point);
            if(!selected.canDisplay(point)) {
                String glyph=text.substring(i,end);
                Font fallback=font(CoverStyleSettings.Typeface.SANS,glyph,selected.getStyle(),selected.getSize());
                if(!fallback.canDisplay(point))fallback=BookCoverRenderer.font(glyph,selected.getStyle(),selected.getSize());
                attributed.addAttribute(TextAttribute.FONT,fallback,i,end);
            }
            i=end;
        }
        return new TextLayout(attributed.getIterator(),g.getFontRenderContext());
    }

    static FontMetrics metrics(Graphics2D g) {
        var original=g.getFontMetrics();
        var fallback=g.getFont().canDisplay('中')?original:g.getFontMetrics(font(CoverStyleSettings.Typeface.SANS,"中",g.getFont().getStyle(),g.getFont().getSize()));
        return new FontMetrics(g.getFont()) {
            @Override public int stringWidth(String text){return text.isEmpty()?0:g.getFont().canDisplayUpTo(text)<0?original.stringWidth(text):(int)Math.ceil(layout(g,text).getAdvance());}
            @Override public int getAscent(){return Math.max(original.getAscent(),fallback.getAscent());}
            @Override public int getDescent(){return Math.max(original.getDescent(),fallback.getDescent());}
            @Override public int getLeading(){return Math.max(original.getLeading(),fallback.getLeading());}
            @Override public int getHeight(){return getAscent()+getDescent()+getLeading();}
        };
    }

    static void draw(Graphics2D g,String text,int x,int y) {
        if(text.isEmpty())return;
        if(g.getFont().canDisplayUpTo(text)<0)g.drawString(text,x,y);
        else layout(g,text).draw(g,x,y);
    }

    static List<String> wrap(String text,FontMetrics metrics,int width) {
        if(metrics.getFont().canDisplay('中'))return BookCoverRenderer.wrap(text,metrics,width);
        var result=new ArrayList<String>();var line=new StringBuilder();
        var breaks=BreakIterator.getLineInstance(Locale.ROOT);breaks.setText(text);
        int start=breaks.first();
        for(int end=breaks.next();end!=BreakIterator.DONE;start=end,end=breaks.next()) {
            String part=text.substring(start,end);
            if(!line.isEmpty()&&metrics.stringWidth(line+part)>width){result.add(line.toString().stripTrailing());line.setLength(0);}
            if(line.isEmpty())part=part.stripLeading();
            String word=part.stripTrailing();
            if(metrics.stringWidth(word)<=width){line.append(part);continue;}
            var pieces=BookCoverRenderer.wrap(word,metrics,width);
            for(int i=0;i<pieces.size()-1;i++)result.add(pieces.get(i));
            if(!pieces.isEmpty())line.append(pieces.get(pieces.size()-1));
            if(word.length()<part.length())line.append(' ');
        }
        if(!line.isEmpty())result.add(line.toString().stripTrailing());
        return result;
    }
}
