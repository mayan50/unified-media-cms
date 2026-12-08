package com.unifiedmedia.cms.pipeline.nodes.reader;

import org.junit.jupiter.api.Test;
import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import static org.junit.jupiter.api.Assertions.*;

class TxtEncodingTest {
    private static final String TEXT = "第一章 开始\r\n中文正文，保留换行。𠀀";
    @Test void utf8AndAsciiRemainExact() {
        assertEquals(TEXT, TxtEncoding.decode(TEXT.getBytes(StandardCharsets.UTF_8), null).content());
        assertEquals("hello\r\nworld", TxtEncoding.decode("hello\r\nworld".getBytes(StandardCharsets.US_ASCII), "AUTO").content());
    }
    @Test void chineseLegacyUsesGb18030Strictly() {
        assertEquals(TEXT, TxtEncoding.decode(TEXT.getBytes(Charset.forName("GB18030")), "AUTO").content());
        assertEquals("中文", TxtEncoding.decode("中文".getBytes(Charset.forName("GBK")), "AUTO").content());
    }
    @Test void utf16BomBothDirections() {
        for (var charset : new Charset[]{StandardCharsets.UTF_16LE, StandardCharsets.UTF_16BE}) {
            var decoded = TxtEncoding.decode(("\uFEFF" + TEXT).getBytes(charset), "AUTO");
            assertEquals(TEXT, decoded.content());
            assertEquals(charset, decoded.charset());
        }
    }
    @Test void explicitBig5AndBomlessUtf16() {
        assertEquals("繁體中文正文", TxtEncoding.decode("繁體中文正文".getBytes(Charset.forName("Big5")), "Big5").content());
        assertEquals(TEXT, TxtEncoding.decode(TEXT.getBytes(StandardCharsets.UTF_16LE), "UTF-16LE").content());
    }
    @Test void brokenBomDoesNotFallBack() {
        assertThrows(IllegalStateException.class, () -> TxtEncoding.decode(new byte[]{(byte)239,(byte)187,(byte)191,(byte)129}, "AUTO"));
        assertThrows(IllegalStateException.class, () -> TxtEncoding.decode(new byte[]{(byte)255,(byte)254,65}, "AUTO"));
    }
    @Test void binaryAndInvalidBytesFail() {
        for (byte[] bytes : new byte[][]{ { (byte)129 }, {1,2,3} })
            assertThrows(IllegalStateException.class, () -> TxtEncoding.decode(bytes, "AUTO"));
    }
    @Test void sparseLegacyControlNoiseDoesNotRejectAnOtherwiseReadableBook() {
        String paragraph="普通印刷正文，保留原来的文字、标点和换行。\r\n".repeat(1000);
        String source=paragraph+"\u001b"+paragraph+"\u001e"+paragraph+"\u001f";
        byte[] bytes=source.getBytes(Charset.forName("GB18030")),original=bytes.clone();
        assertEquals(paragraph.repeat(3),TxtEncoding.decode(bytes,"AUTO").content());
        assertArrayEquals(original,bytes);
        assertThrows(IllegalStateException.class,()->TxtEncoding.decode(("\u0001正文\u0002").repeat(100).getBytes(StandardCharsets.UTF_8),"AUTO"));
    }
    @Test void nulPaddingIsCleanedOnlyAfterDecodingWithoutChangingSourceBytes() {
        for (Charset charset : new Charset[]{StandardCharsets.UTF_8, Charset.forName("GB18030")}) {
            byte[] bytes = "中文\u0000正文\r\n尾部\u0000".getBytes(charset);
            byte[] original = bytes.clone();
            assertEquals("中文正文\r\n尾部", TxtEncoding.decode(bytes, "AUTO").content());
            assertArrayEquals(original, bytes);
        }
    }
    @Test void automaticUnicodeAndTraditionalChineseNeedNoUserEncodingChoice() {
        assertEquals("AB", TxtEncoding.decode(new byte[]{65,0,66,0}, "AUTO").content());
        for (String name : new String[]{"UTF-32LE", "UTF-32BE"}) {
            assertEquals(TEXT, TxtEncoding.decode(("\uFEFF"+TEXT).getBytes(Charset.forName(name)), "AUTO").content());
        }
        String traditional = "繁體中文書籍內容，這是小說的一個章節，作者寫下新的故事。".repeat(50);
        assertEquals(traditional, TxtEncoding.decode(traditional.getBytes(Charset.forName("Big5")), "AUTO").content());
    }
    @Test void explicitMismatchAndInvalidConfigurationFailSafely() {
        assertThrows(IllegalStateException.class, () -> TxtEncoding.decode(("\uFEFF"+TEXT).getBytes(StandardCharsets.UTF_16LE), "UTF-8"));
        assertThrows(IllegalStateException.class, () -> TxtEncoding.decode("中文".getBytes(Charset.forName("GBK")), "UTF-8"));
        for(Object mode : new Object[]{"private-config-value", 123, ""}) {
            var error=assertThrows(IllegalStateException.class, () -> TxtEncoding.decode(new byte[]{65},mode));
            assertFalse(error.getMessage().contains(String.valueOf(mode)) && !String.valueOf(mode).isEmpty());
        }
    }

    @Test void autoRetainsReadableLegacyBookAndReportsIsolatedDamagedBytes() {
        byte[] body="第一章\r\n普通小说正文，保持字句和段落，不猜测缺失文字。\r\n".repeat(1000).getBytes(Charset.forName("GB18030"));
        byte[] bytes=java.util.Arrays.copyOf(body,body.length*2+2);
        bytes[body.length]=(byte)0xb9;bytes[body.length+1]='?';
        System.arraycopy(body,0,bytes,body.length+2,body.length);
        byte[] original=bytes.clone();
        var decoded=TxtEncoding.decode(bytes,"AUTO");
        assertEquals(new String(body,Charset.forName("GB18030"))+"\ufffd?"+new String(body,Charset.forName("GB18030")),decoded.content());
        assertEquals(StandardCharsets.UTF_8,decoded.charset());
        assertEquals(java.util.List.of(new com.unifiedmedia.cms.organizer.spi.TextDocumentReader.DecodingIssue(body.length,1)),decoded.issues());
        assertArrayEquals(original,bytes);
        assertThrows(IllegalStateException.class,()->TxtEncoding.decode(bytes,"GB18030"));
        bytes[bytes.length-1]=(byte)0x81;
        assertThrows(IllegalStateException.class,()->TxtEncoding.decode(bytes,"AUTO"));
    }

    @Test void automaticLegacyRecoveryRejectsFrequentDamage() {
        var out=new java.io.ByteArrayOutputStream();
        byte[] body="中文正文，仅用于测试，不能把密集坏字节当正常文本。\r\n".repeat(100).getBytes(Charset.forName("GB18030"));
        for(int i=0;i<100;i++){out.writeBytes(body);out.write(0xb9);out.write('?');}
        assertThrows(IllegalStateException.class,()->TxtEncoding.decode(out.toByteArray(),"AUTO"));
    }

    @Test void autoReadsStrictUtf8BookWithSmallStrictGb18030FooterWithoutLosingText() {
        String body=(TEXT+"\r\n").repeat(3000);
        String footer="资料整理说明：原文保留，尾注也应完整读取。\r\n请核对来源与完整内容。\r\n";
        byte[] head=body.getBytes(StandardCharsets.UTF_8),tail=footer.getBytes(Charset.forName("GB18030"));
        byte[] mixed=java.util.Arrays.copyOf(head,head.length+tail.length);
        System.arraycopy(tail,0,mixed,head.length,tail.length);
        byte[] original=mixed.clone();
        var decoded=TxtEncoding.decode(mixed,"AUTO");
        assertEquals(body+footer,decoded.content());
        assertEquals(StandardCharsets.UTF_8,decoded.charset());
        assertArrayEquals(original,mixed);
        assertThrows(IllegalStateException.class,()->TxtEncoding.decode(mixed,"UTF-8"));
        byte[] broken=java.util.Arrays.copyOf(mixed,mixed.length+1);broken[broken.length-1]=(byte)129;
        assertThrows(IllegalStateException.class,()->TxtEncoding.decode(broken,"AUTO"));
        byte[] corruptBody=mixed.clone();corruptBody[corruptBody.length/3]=(byte)255;
        assertThrows(IllegalStateException.class,()->TxtEncoding.decode(corruptBody,"AUTO"));
    }
}
