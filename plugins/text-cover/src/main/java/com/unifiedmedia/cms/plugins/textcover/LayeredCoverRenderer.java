package com.unifiedmedia.cms.plugins.textcover;

import java.awt.*;
import java.awt.geom.Path2D;
import java.util.List;

/** Three independent layers. All text stays inside a bounded safe area. */
final class LayeredCoverRenderer {
    private LayeredCoverRenderer() {}

    static void draw(Graphics2D g,java.awt.image.BufferedImage canvas,String title,String author,CoverStyleSettings options,
                     Color paper,Color ink,Color accent,boolean photograph) {
        composition(g,options.composition()==null?CoverStyleSettings.Composition.PLAIN:options.composition(),paper,accent);
        decoration(g,options.decoration()==null?CoverStyleSettings.Decoration.NONE:options.decoration(),accent);
        // Typography is independent of composition; check the actual region before painting text.
        var layout=options.layout();
        if(layout==CoverStyleSettings.Layout.VERTICAL_RIGHT || layout==CoverStyleSettings.Layout.VERTICAL_LEFT) {
            boolean right=layout==CoverStyleSettings.Layout.VERTICAL_RIGHT;
            verticalBlock(g,canvas,title,right?310:90,200,150,520,64,options.titleFont(),paper,ink,photograph);
            verticalBlock(g,canvas,author,right?115:375,110,470,240,26,options.authorFont()==null?options.titleFont():options.authorFont(),paper,ink,photograph);
            return;
        }
        if(layout==CoverStyleSettings.Layout.TITLE_LEFT || layout==CoverStyleSettings.Layout.TITLE_RIGHT || layout==CoverStyleSettings.Layout.COLUMNS) {
            boolean reverse=layout==CoverStyleSettings.Layout.TITLE_RIGHT;
            column(g,canvas,title,reverse?290:70,260,layout==CoverStyleSettings.Layout.COLUMNS?200:320,470,64,options.titleFont(),paper,ink,photograph);
            column(g,canvas,author,reverse?70:350,180,layout==CoverStyleSettings.Layout.COLUMNS?220:420,390,25,options.authorFont()==null?options.titleFont():options.authorFont(),paper,ink,photograph);
            return;
        }
        boolean vertical=layout==CoverStyleSettings.Layout.VERTICAL;
        boolean left=layout==CoverStyleSettings.Layout.EDITORIAL || layout==CoverStyleSettings.Layout.SPLIT;
        boolean lower=layout==CoverStyleSettings.Layout.PICTURE;
        int top=switch(layout) {
            case PICTURE -> 540;
            case TOP_CENTER -> 230;
            case LABEL -> 330;
            case FRAME -> 175;
            case BOOKMARK -> 185;
            default -> 150;
        };
        int areaHeight=lower?150:layout==CoverStyleSettings.Layout.LABEL?330:vertical?470:420;
        int fontSize=switch(layout) {
            case STACKED -> 104;
            case EDITORIAL -> 88;
            case SPLIT -> 72;
            case GEOMETRIC -> 80;
            case BOOKMARK -> 68;
            case LABEL -> 62;
            case FRAME, PICTURE -> 48;
            default -> 64;
        };
        int authorY=742;
        if(vertical) {
            vertical(g,canvas,title,options.titleFont(),paper,ink,photograph);
        } else {
            List<String> lines;
            int height;
            while(true) {
                g.setFont(CoverFonts.font(options.titleFont(),title,Font.BOLD,fontSize));
                lines=CoverFonts.wrap(title,CoverFonts.metrics(g),440);
                height=lines.size()*CoverFonts.metrics(g).getHeight();
                if(height<=areaHeight || fontSize<=20)break;
                fontSize-=2;
            }
            if(height>areaHeight)throw new IllegalArgumentException("封面书名过长，无法完整排版");
            int y=top+CoverFonts.metrics(g).getAscent();
            if(layout==CoverStyleSettings.Layout.MINIMAL || layout==CoverStyleSettings.Layout.GEOMETRIC) y=420-height/2+CoverFonts.metrics(g).getAscent();
            for(String line:lines) {
                int width=CoverFonts.metrics(g).stringWidth(line);
                int x=left?80:(600-width)/2;
                text(g,canvas,line,x,y,paper,ink,photograph);
                y+=CoverFonts.metrics(g).getHeight();
            }
            if(layout==CoverStyleSettings.Layout.MINIMAL || layout==CoverStyleSettings.Layout.TOP_CENTER)
                authorY=Math.min(730,y+18);
        }
        g.setFont(CoverFonts.font(options.authorFont()==null?options.titleFont():options.authorFont(),author,Font.PLAIN,23));
        var authors=CoverFonts.wrap(author,CoverFonts.metrics(g),440);
        if(authors.size()>2)throw new IllegalArgumentException("封面作者署名过长，无法完整排版");
        for(int i=0;i<authors.size();i++) {
            String line=authors.get(i);
            int width=CoverFonts.metrics(g).stringWidth(line);
            int x=left?80:layout==CoverStyleSettings.Layout.TOP_CENTER?520-width:(600-width)/2;
            text(g,canvas,line,x,authorY+i*30,paper,ink,photograph);
        }
    }

    private static void text(Graphics2D g,java.awt.image.BufferedImage canvas,String text,int x,int y,Color paper,Color ink,boolean photograph) {
        var m=CoverFonts.metrics(g);Color foreground=ink;
        if(!photograph && minimumContrast(canvas,x,y-m.getAscent(),m.stringWidth(text),m.getHeight(),ink)<4.5) {
            if(minimumContrast(canvas,x,y-m.getAscent(),m.stringWidth(text),m.getHeight(),paper)>=4.5)foreground=paper;
            else photograph=true;
        }
        if(photograph) {
            g.setColor(paper);
            g.fillRoundRect(x-8,y-m.getAscent()-4,m.stringWidth(text)+16,m.getHeight()+8,8,8);
        }
        g.setColor(foreground);CoverFonts.draw(g,text,x,y);
    }

    private static double minimumContrast(java.awt.image.BufferedImage image,int x,int y,int width,int height,Color foreground) {
        double min=21, f=luminance(foreground);
        for(int px=x*2;px<Math.min(image.getWidth(),(x+width)*2);px+=8)for(int py=y*2;py<Math.min(image.getHeight(),(y+height)*2);py+=8) {
            double b=luminance(new Color(image.getRGB(Math.max(0,px),Math.max(0,py))));
            min=Math.min(min,(Math.max(f,b)+.05)/(Math.min(f,b)+.05));
        }
        return min;
    }
    private static double luminance(Color color) {
        return .2126*channel(color.getRed())+.7152*channel(color.getGreen())+.0722*channel(color.getBlue());
    }
    private static double channel(int value) {double n=value/255.0;return n<=.04045?n/12.92:Math.pow((n+.055)/1.055,2.4);}

    private static void vertical(Graphics2D g,java.awt.image.BufferedImage canvas,String title,CoverStyleSettings.Typeface typeface,Color paper,Color ink,boolean photograph) {
        int[] points=title.codePoints().toArray();int size=64;
        while(size>20 && (int)Math.ceil(points.length/(double)(470/(size+12)))*(size+24)>400)size-=2;
        int perColumn=470/(size+12), columns=(points.length+perColumn-1)/perColumn;
        if(columns*(size+24)>400)throw new IllegalArgumentException("封面书名过长，无法完整排版");
        g.setFont(CoverFonts.font(typeface,title,Font.PLAIN,size));
        for(int i=0;i<points.length;i++) {
            String glyph=new String(Character.toChars(points[i]));
            int x=300+(columns-1)*(size+24)/2-(i/perColumn)*(size+24)-CoverFonts.metrics(g).stringWidth(glyph)/2;
            text(g,canvas,glyph,x,210+(i%perColumn)*(size+12),paper,ink,photograph);
        }
    }

    /** Upright glyphs, top to bottom; long text continues in columns from right to left. */
    private static void verticalBlock(Graphics2D g,java.awt.image.BufferedImage canvas,String value,int x,int width,int top,int available,int size,CoverStyleSettings.Typeface face,Color paper,Color ink,boolean photograph) {
        int[] points=value.codePoints().filter(p->!Character.isWhitespace(p)).toArray();
        int rows=1,columns=1,step=1;
        for(;size>=18;size-=2){
            g.setFont(CoverFonts.font(face,value,Font.PLAIN,size));
            step=Math.max(size+10,CoverFonts.metrics(g).getHeight());
            rows=Math.max(1,available/step);columns=(points.length+rows-1)/rows;
            if(columns*(size+20)<=width)break;
        }
        if(size<18)throw new IllegalArgumentException("封面竖排文字过长，无法完整排版");
        for(int i=0;i<points.length;i++){
            String glyph=new String(Character.toChars(points[i]));
            int center=x+width/2+(columns-1)*(size+20)/2-(i/rows)*(size+20);
            text(g,canvas,glyph,center-CoverFonts.metrics(g).stringWidth(glyph)/2,top+CoverFonts.metrics(g).getAscent()+(i%rows)*step,paper,ink,photograph);
        }
    }

    private static void column(Graphics2D g,java.awt.image.BufferedImage canvas,String value,int x,int width,int top,int available,int size,CoverStyleSettings.Typeface face,Color paper,Color ink,boolean photograph) {
        List<String> lines;
        do {g.setFont(CoverFonts.font(face,value,Font.PLAIN,size));lines=CoverFonts.wrap(value,CoverFonts.metrics(g),width);
            if(lines.size()*CoverFonts.metrics(g).getHeight()<=available)break;
            size-=2;
        } while(size>=18);
        if(size<18)throw new IllegalArgumentException("封面文字过长，无法完整排版");
        int y=top+CoverFonts.metrics(g).getAscent();
        for(String line:lines){text(g,canvas,line,x,y,paper,ink,photograph);y+=CoverFonts.metrics(g).getHeight();}
    }

    private static Color blend(Color paper,Color accent,double amount) {
        return new Color((int)(paper.getRed()*(1-amount)+accent.getRed()*amount),
                (int)(paper.getGreen()*(1-amount)+accent.getGreen()*amount),
                (int)(paper.getBlue()*(1-amount)+accent.getBlue()*amount));
    }

    private static void composition(Graphics2D g,CoverStyleSettings.Composition value,Color paper,Color accent) {
        Color quiet=blend(paper,accent,.14);
        // Bold accent stays outside the title/author safe region; tonal shapes can extend behind it.
        switch(value) {
            case PLAIN -> { }
            case SPLIT -> { g.setColor(accent);g.fillRect(0,0,600,380); }
            case SIDE -> { g.setColor(accent);g.fillRect(0,0,180,840); }
            case DIAGONAL -> {
                g.setColor(quiet);g.fillPolygon(new int[]{0,600,600,0},new int[]{0,0,440,740},4);
                g.setColor(accent);g.fillPolygon(new int[]{340,600,600},new int[]{0,0,125},3);
                g.fillPolygon(new int[]{0,0,210},new int[]{740,840,840},3);
            }
            case CIRCLES -> {
                g.setColor(quiet);g.fillOval(230,-130,500,500);g.fillOval(-220,450,520,520);
                g.setColor(accent);g.fillOval(470,20,100,100);g.fillOval(-50,760,120,120);
            }
            case QUIET_CIRCLES -> {g.setColor(quiet);g.fillOval(250,-130,480,480);g.fillOval(-180,520,460,460);}
            case WAVES -> {
                for(int i=0;i<3;i++){var wave=new Path2D.Double();wave.moveTo(0,650+i*55);wave.curveTo(180,510+i*70,360,820+i*20,600,620+i*65);wave.lineTo(600,840);wave.lineTo(0,840);wave.closePath();g.setColor(blend(paper,accent,.12+i*.15));g.fill(wave);}
            }
            case ORBIT -> {g.setColor(quiet);g.setStroke(new BasicStroke(14));for(int i=0;i<4;i++)g.drawOval(270-i*38,-190-i*38,440+i*76,440+i*76);g.setStroke(new BasicStroke(2));}
            case STEPS -> {g.setColor(quiet);g.fillPolygon(new int[]{0,90,90,180,180,270,270,600,600,0},new int[]{600,600,660,660,720,720,780,780,840,840},10);g.setColor(accent);g.fillRect(0,810,600,30);}
            case DIAMOND -> {g.setColor(quiet);g.fillPolygon(new int[]{-200,80,360,80},new int[]{80,-200,80,360},4);g.fillPolygon(new int[]{350,580,810,580},new int[]{800,570,800,1030},4);}
            case GRID -> {g.setColor(quiet);g.setStroke(new BasicStroke(2));for(int x=20;x<600;x+=40)for(int y=20;y<840;y+=40)if(x<65||x>535||y<100||y>785)g.drawRect(x,y,18,18);}
            case ARCH -> {
                g.setColor(accent);g.fillRoundRect(40,40,520,920,520,520);
                g.setColor(quiet);g.fillRoundRect(58,90,484,900,484,484);
                g.setColor(paper);g.fillRect(74,250,452,545);
            }
            case WINDOW -> {
                g.setColor(accent);g.fillRect(0,0,600,840);
                g.setColor(quiet);g.fillRect(24,24,552,792);
                g.setColor(paper);g.fillRect(56,116,488,680);
            }
            case HORIZON -> {
                var wave=new Path2D.Double();wave.moveTo(0,600);wave.curveTo(170,500,320,770,600,570);wave.lineTo(600,840);wave.lineTo(0,840);wave.closePath();
                g.setColor(quiet);g.fill(wave);
                var edge=new Path2D.Double();edge.moveTo(0,800);edge.curveTo(200,735,450,860,600,770);edge.lineTo(600,840);edge.lineTo(0,840);edge.closePath();g.setColor(accent);g.fill(edge);
            }
            default -> throw new IllegalArgumentException("背景构图未确定");
        }
    }

    private static void decoration(Graphics2D g,CoverStyleSettings.Decoration value,Color accent) {
        g.setColor(accent);g.setStroke(new BasicStroke(2));
        switch(value) {
            case NONE -> { }
            case FRAME -> {g.drawRect(30,30,540,780);g.drawRect(38,38,524,764);}
            case RULES -> {g.fillRect(80,114,55,4);g.fillRect(80,690,440,2);}
            case BOOKMARK -> {g.fillPolygon(new int[]{480,520,520,500,480},new int[]{0,0,116,98,116},5);}
            case CORNERS -> {
                for(int x:new int[]{36,564})for(int y:new int[]{36,804}) {
                    g.drawLine(x,y,x+(x<300?60:-60),y);g.drawLine(x,y,x,y+(y<420?60:-60));
                }
            }
            case SINGLE -> g.drawRect(32,32,536,776);
            case ROUNDED -> g.drawRoundRect(32,32,536,776,48,48);
            case BROKEN -> {g.drawLine(32,32,200,32);g.drawLine(400,32,568,32);g.drawLine(32,32,32,808);g.drawLine(568,32,568,808);g.drawLine(32,808,200,808);g.drawLine(400,808,568,808);}
            case ORNAMENT -> {for(int x:new int[]{45,555})for(int y:new int[]{45,795}){g.drawOval(x-9,y-9,18,18);g.drawLine(x,y,x+(x<300?55:-55),y);g.drawLine(x,y,x,y+(y<420?55:-55));}}
            case SEAL -> {g.drawRect(510,755,34,34);g.drawPolygon(new int[]{527,539,527,515},new int[]{758,772,786,772},4);}
            case DOTS -> {for(int i=0;i<3;i++)g.fillOval(280+i*16,108,6,6);}
            default -> throw new IllegalArgumentException("装饰未确定");
        }
    }
}
