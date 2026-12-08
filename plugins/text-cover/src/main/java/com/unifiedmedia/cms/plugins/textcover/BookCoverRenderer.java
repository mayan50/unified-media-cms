package com.unifiedmedia.cms.plugins.textcover;

import javax.imageio.ImageIO;
import java.awt.*;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.UUID;

/** Bounded, offline rendering. No files, URL reads, database writes or EPUB dependencies. */
public class BookCoverRenderer {
    public static final int WIDTH = 600;
    public static final int HEIGHT = 840;
    public static final int OUTPUT_WIDTH = 1200;
    public static final int OUTPUT_HEIGHT = 1680;

    /** Store the actual appearance, not RANDOM, so sharing/moving a cover cannot re-roll it. */
    public CoverStyleSettings effectiveOptions(UUID version,CoverStyleSettings options) {
        int seed=version.hashCode();
        var layouts=java.util.Arrays.stream(CoverStyleSettings.Layout.values()).filter(value -> value!=CoverStyleSettings.Layout.RANDOM).toArray(CoverStyleSettings.Layout[]::new);
        return new CoverStyleSettings(options.layout()==CoverStyleSettings.Layout.RANDOM
                ?(options.layered()?layouts[Math.floorMod(seed,layouts.length)]:CoverStyleSettings.Layout.values()[Math.floorMod(seed,3)]):options.layout(),
                options.palette()==CoverStyleSettings.Palette.RANDOM
                ?CoverStyleSettings.Palette.values()[Math.floorMod(Integer.rotateLeft(seed,11),options.layered()?CoverStyleSettings.Palette.values().length-1:3)]:options.palette(),options.backgroundId(),
                options.composition()==CoverStyleSettings.Composition.RANDOM?CoverStyleSettings.Composition.values()[Math.floorMod(Integer.rotateLeft(seed,7),CoverStyleSettings.Composition.values().length-1)]:options.composition(),
                options.decoration()==CoverStyleSettings.Decoration.RANDOM?CoverStyleSettings.Decoration.values()[Math.floorMod(Integer.rotateLeft(seed,17),CoverStyleSettings.Decoration.values().length-1)]:options.decoration(),options.titleFont(),options.authorFont());
    }

    public byte[] render(String title, String author, UUID version, CoverStyleSettings options) {
        return render(title, author, version, options, null);
    }

    /** Only normalized, fingerprinted managed image bytes enter this offline rendering boundary. */
    public byte[] render(String title, String author, UUID version, CoverStyleSettings options,
                         byte[] customBackground) {
        title = checked(title, false);
        author = checked(author, true);
        if (version == null || options == null) throw new IllegalArgumentException("封面版本与配置不能为空");
        if (options.backgroundId()!=null && customBackground==null)
            throw new IllegalStateException("指定封面背景未加载，未回退到纯色封面");
        // Preserve existing RANDOM selections when adding a new explicit layout.
        var effective=effectiveOptions(version,options);
        var layout=effective.layout();var palette=effective.palette();
        Color background = switch (palette) {
            case INK -> new Color(31, 42, 61);
            case FOREST -> new Color(32, 70, 59);
            case SAND -> new Color(231, 219, 192);
            case PLUM -> new Color(77, 42, 66);
            case PAPER -> new Color(243, 239, 229);
            case TERRACOTTA -> new Color(155, 65, 45);
            case CHARCOAL -> new Color(39, 42, 46);
            case MIST -> new Color(204, 219, 229);
            case CELADON -> new Color(207, 222, 206);
            case WINE -> new Color(97, 36, 53);
            case DUSK -> new Color(80, 72, 105);
            case WARM_GREY -> new Color(220, 215, 207);
            case CORAL -> new Color(0xe99887);
            case PURPLE_GOLD -> new Color(0x352449);
            case NAVY_CYAN -> new Color(0x14213d);
            case GRAPHITE_YELLOW -> new Color(0x282d31);
            case NAVY_COPPER -> new Color(0x182d42);
            case GREEN_GOLD -> new Color(0x193d33);
            case IVORY_RED -> new Color(0xf6f0e5);
            case BURGUNDY_GOLD -> new Color(0x712e3a);
            case DUST_BLUE -> new Color(0x7795a4);
            case SAGE_CLAY -> new Color(0xa0b09b);
            case MIDNIGHT_BLUE -> new Color(0x111821);
            case CLAY_SAND -> new Color(0xad503f);
            case ROSE_CREAM -> new Color(0xf1d4dc);
            case LILAC_PLUM -> new Color(0xded5e8);
            default -> throw new IllegalStateException("封面配色不可用");
        };
        Color foreground = java.util.Set.of(CoverStyleSettings.Palette.SAND, CoverStyleSettings.Palette.PAPER,
                CoverStyleSettings.Palette.MIST, CoverStyleSettings.Palette.CELADON, CoverStyleSettings.Palette.WARM_GREY).contains(palette)
                ? new Color(58, 48, 37) : new Color(241, 232, 208);
        foreground = switch(palette) {
            case CORAL -> new Color(0x49312b);
            case PURPLE_GOLD -> new Color(0xe8e0f1);
            case NAVY_CYAN -> new Color(0xb5d8e9);
            case GRAPHITE_YELLOW -> new Color(0xf6f3ea);
            case NAVY_COPPER -> new Color(0xf4e9d6);
            case GREEN_GOLD -> new Color(0xf0e6ce);
            case IVORY_RED -> new Color(0x242424);
            case BURGUNDY_GOLD -> new Color(0xf3e9d8);
            case DUST_BLUE -> new Color(0x172d37);
            case SAGE_CLAY -> new Color(0x243528);
            case MIDNIGHT_BLUE -> new Color(0xa9b5c1);
            case CLAY_SAND -> new Color(0xfff3df);
            case ROSE_CREAM -> new Color(0x642d48);
            case LILAC_PLUM -> new Color(0x493451);
            default -> foreground;
        };
        // Existing palette identifiers retain their exact two-colour rendering.
        Color accent = switch(palette) {
            case CORAL -> new Color(0xfff0c7);
            case PURPLE_GOLD -> new Color(0xe2b55e);
            case NAVY_CYAN -> new Color(0x3ee0cd);
            case GRAPHITE_YELLOW -> new Color(0xf5c842);
            case NAVY_COPPER -> new Color(0xbe8555);
            case GREEN_GOLD -> new Color(0xc5a267);
            case IVORY_RED -> new Color(0xc74436);
            case BURGUNDY_GOLD -> new Color(0xad8b51);
            case DUST_BLUE -> new Color(0xf4e9db);
            case SAGE_CLAY -> new Color(0xc67856);
            case MIDNIGHT_BLUE -> new Color(0x347ff5);
            case CLAY_SAND -> new Color(0xe8d4b2);
            case ROSE_CREAM -> new Color(0xfff5e4);
            case LILAC_PLUM -> new Color(0xb68a56);
            default -> foreground;
        };
        var image = new BufferedImage(OUTPUT_WIDTH, OUTPUT_HEIGHT, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = image.createGraphics();
        BufferedImage backgroundImage = null;
        try {
            // Render text and shapes at output resolution, not by upscaling a raster cover.
            graphics.scale(2,2);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setColor(background);
            graphics.fillRect(0, 0, WIDTH, HEIGHT);
            if (customBackground != null) {
                if(customBackground.length>12*1024*1024)throw new IllegalArgumentException("背景图片过大");
                backgroundImage = ImageIO.read(new java.io.ByteArrayInputStream(customBackground));
                if(backgroundImage==null||!((backgroundImage.getWidth()==WIDTH&&backgroundImage.getHeight()==HEIGHT)
                        ||(backgroundImage.getWidth()==OUTPUT_WIDTH&&backgroundImage.getHeight()==OUTPUT_HEIGHT)))
                    throw new IllegalArgumentException("背景图片不是标准封面图片");
                // Alpha blends over the selected palette; layout and text alignment stay unchanged.
                graphics.drawImage(backgroundImage, 0, 0, WIDTH, HEIGHT, null);
            }
            if(effective.layered()) {
                LayeredCoverRenderer.draw(graphics,image,title,author,effective,background,foreground,accent,customBackground!=null);
            } else {
            graphics.setColor(accent);
            if (layout == CoverStyleSettings.Layout.BOOKMARK) {
                graphics.fillRect(34,0,18,HEIGHT);
                graphics.fillRect(76,90,70,4);
            } else if (layout == CoverStyleSettings.Layout.LABEL) {
                graphics.setColor(foreground);
                graphics.fillRect(28,260,544,290);
                graphics.setColor(background);
            } else if (layout == CoverStyleSettings.Layout.PICTURE) {
                // A solid text zone keeps arbitrary uploaded photographs readable.
                graphics.setColor(background);
                graphics.fillRect(0,550,WIDTH,290);
                graphics.setColor(accent);
                graphics.fillRect(58,590,55,4);
            } else if (layout == CoverStyleSettings.Layout.STACKED) {
                graphics.drawLine(62,100,538,100);
                graphics.drawLine(62,730,538,730);
            } else if (layout == CoverStyleSettings.Layout.EDITORIAL) {
                graphics.fillRect(58,70,5,70);
                graphics.fillRect(58,710,484,2);
            } else if (layout == CoverStyleSettings.Layout.SPLIT) {
                graphics.setColor(foreground);
                graphics.fillRect(0,0,WIDTH,380);
                graphics.setColor(accent.equals(foreground) ? background : accent);
                graphics.fillRect(58,75,56,6);
            } else if (layout == CoverStyleSettings.Layout.GEOMETRIC) {
                graphics.setColor(new Color(accent.getRed(),accent.getGreen(),accent.getBlue(),35));
                graphics.fillOval(250,-130,480,480);
                graphics.fillOval(-180,520,460,460);
                graphics.setColor(accent);
                graphics.fillRect(62,140,60,5);
            } else if (layout == CoverStyleSettings.Layout.FRAME) {
                graphics.setStroke(new BasicStroke(2));
                graphics.drawRect(32, 32, WIDTH - 65, HEIGHT - 65);
                graphics.drawRect(40, 40, WIDTH - 81, HEIGHT - 81);
            } else if (layout == CoverStyleSettings.Layout.CLASSIC) {
                graphics.fillRect((WIDTH - 56) / 2, 100, 56, 5);
                graphics.fillRect(62, 716, WIDTH - 124, 2);
            }
            graphics.setColor(layout == CoverStyleSettings.Layout.LABEL || layout == CoverStyleSettings.Layout.SPLIT ? background : foreground);
            if (layout == CoverStyleSettings.Layout.VERTICAL) {
                drawVertical(graphics,title,author);
            } else {
            boolean topCentered = layout == CoverStyleSettings.Layout.TOP_CENTER;
            boolean leftAligned = layout == CoverStyleSettings.Layout.EDITORIAL || layout == CoverStyleSettings.Layout.SPLIT;
            int initialSize = switch(layout) {
                case EDITORIAL -> 96;
                case SPLIT -> 72;
                case GEOMETRIC -> 80;
                case STACKED -> 112;
                case BOOKMARK -> 68;
                case LABEL -> 62;
                case PICTURE -> 48;
                default -> topCentered ? 64 : 48;
            };
            Font titleFont = font(title, topCentered ? Font.PLAIN : Font.BOLD, initialSize);
            java.util.List<String> lines;
            do {
                graphics.setFont(titleFont);
                lines = wrap(title, graphics.getFontMetrics(), WIDTH - 124);
                int maxLines = layout == CoverStyleSettings.Layout.SPLIT || layout == CoverStyleSettings.Layout.LABEL
                        || layout == CoverStyleSettings.Layout.PICTURE ? 2
                        : layout == CoverStyleSettings.Layout.STACKED ? 4
                        : leftAligned || layout == CoverStyleSettings.Layout.GEOMETRIC || topCentered ? 4 : 8;
                int titleHeight=lines.size()*graphics.getFontMetrics().getHeight();
                boolean fitsHeight=(layout!=CoverStyleSettings.Layout.STACKED || titleHeight<=440)
                        && (layout!=CoverStyleSettings.Layout.PICTURE || titleHeight<=88);
                if ((lines.size() <= maxLines && fitsHeight) || titleFont.getSize() <= 18) break;
                titleFont = titleFont.deriveFont((float) titleFont.getSize() - 2);
            } while (true);
            if (lines.size() > 20) throw new IllegalArgumentException("封面书名过长，无法完整排版");
            if (layout == CoverStyleSettings.Layout.SPLIT && lines.size() > 3)
                throw new IllegalArgumentException("封面书名过长，请选择其他排版");
            if ((layout == CoverStyleSettings.Layout.LABEL || layout == CoverStyleSettings.Layout.PICTURE) && lines.size()>2)
                throw new IllegalArgumentException("封面书名过长，请选择其他排版");
            int lineHeight = graphics.getFontMetrics().getHeight();
            int y = layout == CoverStyleSettings.Layout.MINIMAL
                    ? Math.max(130, (HEIGHT - lines.size() * lineHeight) / 2)
                    : layout == CoverStyleSettings.Layout.GEOMETRIC ? Math.max(250,440-lines.size()*lineHeight/2)
                    : layout == CoverStyleSettings.Layout.LABEL ? 355
                    : layout == CoverStyleSettings.Layout.PICTURE ? 650
                    : topCentered ? 280 : 200;
            for (String line : lines) {
                int x = leftAligned ? 62 : (WIDTH - graphics.getFontMetrics().stringWidth(line)) / 2;
                graphics.drawString(line, x, y);
                y += lineHeight;
            }
            graphics.setColor(foreground);
            graphics.setFont(font(author, Font.PLAIN, topCentered ? 32 : 23));
            var authorLines = wrap(author, graphics.getFontMetrics(), WIDTH - 124);
            if (authorLines.size() > 3) throw new IllegalArgumentException("封面作者署名过长，无法完整排版");
            int authorY = topCentered ? y + 18 : layout == CoverStyleSettings.Layout.MINIMAL ? y + 26 : Math.max(y + 38, 650);
            if(layout == CoverStyleSettings.Layout.PICTURE) authorY=Math.max(y+18,755);
            int authorLineHeight = topCentered ? graphics.getFontMetrics().getHeight() : 28;
            if (authorY + authorLines.size() * authorLineHeight > 790)
                throw new IllegalArgumentException("封面文字过长，无法完整排版");
            for (String line : authorLines) {
                int authorX = leftAligned ? 62 : topCentered ? WIDTH - 62 - graphics.getFontMetrics().stringWidth(line)
                        : (WIDTH - graphics.getFontMetrics().stringWidth(line)) / 2;
                graphics.drawString(line, authorX, authorY);
                authorY += authorLineHeight;
            }
            }
            }
            var output = new ByteArrayOutputStream();
            if (!ImageIO.write(image, "png", output)) throw new IllegalStateException("封面图片编码不可用");
            return output.toByteArray();
        } catch (java.io.IOException failure) {
            throw new IllegalStateException("封面生成失败");
        } finally {
            graphics.dispose();
            if (backgroundImage != null) backgroundImage.flush();
            image.flush();
        }
    }

    private static void drawVertical(Graphics2D graphics,String title,String author) {
        int[] points=title.codePoints().toArray();
        int size=64;
        while(size>20 && (int)Math.ceil(points.length/(double)(520/(size+12)))*(size+24)>400)size-=2;
        int perColumn=520/(size+12);
        int columns=(points.length+perColumn-1)/perColumn;
        if(columns*(size+24)>400)throw new IllegalArgumentException("封面书名过长，请选择其他排版");
        graphics.setFont(font(title,Font.PLAIN,size));
        int right=WIDTH/2+(columns-1)*(size+24)/2;
        for(int i=0;i<points.length;i++){
            String glyph=new String(Character.toChars(points[i]));
            graphics.drawString(glyph,right-(i/perColumn)*(size+24)-graphics.getFontMetrics().stringWidth(glyph)/2,160+(i%perColumn)*(size+12));
        }
        graphics.drawLine(110,700,490,700);
        graphics.setFont(font(author,Font.PLAIN,23));
        var lines=wrap(author,graphics.getFontMetrics(),400);
        if(lines.size()>2)throw new IllegalArgumentException("封面作者署名过长，无法完整排版");
        for(int i=0;i<lines.size();i++)graphics.drawString(lines.get(i),(WIDTH-graphics.getFontMetrics().stringWidth(lines.get(i)))/2,745+i*28);
    }

    static Font font(String text, int style, int size) {
        Font logical = new Font(Font.DIALOG, style, size);
        if (logical.canDisplayUpTo(text) < 0) return logical;
        for (Font candidate : GraphicsEnvironment.getLocalGraphicsEnvironment().getAllFonts()) {
            if (candidate.canDisplayUpTo(text) < 0) return candidate.deriveFont(style, (float) size);
        }
        throw new IllegalStateException("运行环境缺少封面文字字体，请安装支持该语言的字体");
    }

    private static String checked(String value, boolean optional) {
        if (optional && value == null) return "";
        if (value == null || (!optional && value.isBlank()) || value.length() > 1024
                || value.codePoints().anyMatch(Character::isISOControl))
            throw new IllegalArgumentException("封面文字为空、过长或包含不支持字符");
        return value.strip();
    }

    static java.util.List<String> wrap(String text, FontMetrics metrics, int width) {
        var lines = new ArrayList<String>();
        StringBuilder line = new StringBuilder();
        for (int point : text.codePoints().toArray()) {
            String next = new String(Character.toChars(point));
            if (!line.isEmpty() && metrics.stringWidth(line + next) > width) {
                lines.add(line.toString());
                line.setLength(0);
            }
            line.append(next);
        }
        if (!line.isEmpty()) lines.add(line.toString());
        return lines;
    }
}
