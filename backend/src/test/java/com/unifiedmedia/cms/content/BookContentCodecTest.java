package com.unifiedmedia.cms.content;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.zip.GZIPOutputStream;
import static org.assertj.core.api.Assertions.*;

class BookContentCodecTest {
    @TempDir Path root;

    @Test void compressedUnicodeRoundTripsAndUsesLessSpace() throws Exception {
        String text="第一章\r\n正文包含中英文与🙂，空行也保留。\n\n".repeat(5000);
        Path encoded=root.resolve("body.gz");
        long logical=BookContentCodec.write(encoded,text,BookContentCodec.Encoding.GZIP,1024*1024);
        assertThat(logical).isEqualTo(text.getBytes(StandardCharsets.UTF_8).length);
        assertThat(Files.size(encoded)).isLessThan(logical/2);
        assertThat(BookContentCodec.read(encoded,BookContentCodec.Encoding.GZIP,logical,1024*1024)).isEqualTo(text);
    }

    @Test void plainRepresentationIsReadableWithoutCompression() throws Exception {
        Path file=root.resolve("body"); String text="正文\nSecond line";
        long size=BookContentCodec.write(file,text,BookContentCodec.Encoding.IDENTITY,100);
        assertThat(Files.readString(file)).isEqualTo(text);
        assertThat(BookContentCodec.read(file,BookContentCodec.Encoding.IDENTITY,size,100)).isEqualTo(text);
    }

    @Test void encodingHandlesSurrogatePairAcrossBufferBoundary() throws Exception {
        String text="a".repeat(8191)+"🙂"+"后续";
        Path file=root.resolve("body.gz");
        long size=BookContentCodec.write(file,text,BookContentCodec.Encoding.GZIP,20000);
        assertThat(BookContentCodec.read(file,BookContentCodec.Encoding.GZIP,size,20000)).isEqualTo(text);
    }

    @Test void expansionLimitRejectsCompressedBomb() throws Exception {
        Path file=root.resolve("bomb.gz");
        try(var out=new GZIPOutputStream(Files.newOutputStream(file))) { out.write("a".repeat(10000).getBytes(StandardCharsets.UTF_8)); }
        assertThatThrownBy(()->BookContentCodec.read(file,BookContentCodec.Encoding.GZIP,-1,128))
                .isInstanceOf(java.io.IOException.class).hasMessage("正文超过受管内容大小限制");
    }

    @Test void writeLimitCountsBytesNotCharacters() {
        assertThatThrownBy(()->BookContentCodec.write(root.resolve("body.gz"),"中文",BookContentCodec.Encoding.GZIP,5))
                .isInstanceOf(java.io.IOException.class);
    }

    @Test void corruptOrTruncatedGzipDoesNotReturnPartialBody() throws Exception {
        Path file=root.resolve("body.gz");
        BookContentCodec.write(file,"私有正文".repeat(100),BookContentCodec.Encoding.GZIP,10000);
        byte[] bytes=Files.readAllBytes(file); Files.write(file,java.util.Arrays.copyOf(bytes,bytes.length-3));
        assertThatThrownBy(()->BookContentCodec.read(file,BookContentCodec.Encoding.GZIP,-1,10000))
                .isInstanceOf(java.io.IOException.class).hasMessageNotContaining("私有正文");
    }

    @Test void decodedLengthAndUtf8AreBothStrict() throws Exception {
        Path file=root.resolve("body"); Files.writeString(file,"hello");
        assertThatThrownBy(()->BookContentCodec.read(file,BookContentCodec.Encoding.IDENTITY,6,100))
                .isInstanceOf(java.io.IOException.class).hasMessage("正文长度校验失败");
        Files.write(file,new byte[]{(byte)0xc3,0x28});
        assertThatThrownBy(()->BookContentCodec.read(file,BookContentCodec.Encoding.IDENTITY,2,100))
                .isInstanceOf(java.nio.charset.CharacterCodingException.class);
    }
}
