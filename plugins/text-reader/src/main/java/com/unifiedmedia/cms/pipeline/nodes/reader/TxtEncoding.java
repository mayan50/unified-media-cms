package com.unifiedmedia.cms.pipeline.nodes.reader;

import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.List;

/** Local bounded decoding. Sparse legacy damage is explicit in the result, never silently discarded. */
final class TxtEncoding {
    static final List<String> OPTIONS = List.of("AUTO", "UTF-8", "UTF-16LE", "UTF-16BE", "GB18030", "GBK", "Big5");
    record Decoded(Charset charset, String content,
                   List<com.unifiedmedia.cms.organizer.spi.TextDocumentReader.DecodingIssue> issues) {
        Decoded(Charset charset,String content){this(charset,content,List.of());}
    }

    static Decoded decode(byte[] bytes, Object configured) {
        String mode = configured == null ? "AUTO" : configured instanceof String s ? s.trim() : "";
        if (!OPTIONS.contains(mode)) throw new IllegalStateException("文本编码配置无效，请选择受支持的编码");
        Charset bom = bomCharset(bytes);
        if (!mode.equals("AUTO")) {
            Charset explicit = Charset.forName(mode);
            if (bom != null && !bom.equals(explicit))
                throw new IllegalStateException("指定编码与文件编码标记不一致，请选择自动识别或正确编码");
            return checked(bytes, explicit);
        }
        // A BOM is authoritative. Broken BOM-marked data never falls through to another encoding.
        if (bom != null) return checked(bytes, bom);
        Charset unicode = bomlessUnicode(bytes);
        if (unicode != null) return checked(bytes, unicode);
        String utf8 = strictDecode(bytes, StandardCharsets.UTF_8);
        if (utf8 != null) return checkedContent(utf8, StandardCharsets.UTF_8);
        var detector = new org.mozilla.universalchardet.UniversalDetector(null);
        // Bounded sample, local only. Validate the entire body strictly after detection.
        detector.handleData(bytes, 0, Math.min(bytes.length, 262144));
        detector.dataEnd();
        String detected = detector.getDetectedCharset();
        // Very short Chinese titles are often misclassified as single-byte Cyrillic text.
        // Use the product's Chinese-text fallback only for this evidence-poor short case.
        if (bytes.length < 32 && (detected == null
                || !detected.toUpperCase(java.util.Locale.ROOT).matches(".*(UTF|BIG.?5|GB|SHIFT|EUC|ISO-2022).*"))) {
            Charset chinese = Charset.forName("GB18030");
            String shortText = strictDecode(bytes, chinese);
            if (shortText != null && shortText.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN))
                return checkedContent(shortText, chinese);
        }
        if (detected != null && Charset.isSupported(detected)) {
            Charset inferred = Charset.forName(detected);
            String text = strictDecode(bytes, inferred);
            if (text != null) return checkedContent(text, inferred);
        }
        Charset charset = Charset.forName("GB18030");
        String text = strictDecode(bytes, charset);
        // Automatic fallback is intended for Chinese books, not arbitrary binary/Latin text.
        // Abnormal controls after successful decoding are not an encoding failure to retry.
        if (text != null && text.codePoints().anyMatch(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN))
            return checkedContent(text, charset);
        Decoded mixed = utf8WithLegacyTail(bytes);
        if (mixed != null) return mixed;
        // Recover isolated damage only when local detection identifies this Chinese encoding.
        // BOM-marked files, explicit overrides and truncated tails retain strict behavior.
        if(bytes.length>=16384 && detected!=null && detected.toUpperCase(java.util.Locale.ROOT).matches("GB(?:18030|K|2312)")) {
            var input=ByteBuffer.wrap(bytes);
            var buffer=CharBuffer.allocate(8192);
            var decoder=charset.newDecoder();
            var recovered=new StringBuilder();
            var issues=new java.util.ArrayList<com.unifiedmedia.cms.organizer.spi.TextDocumentReader.DecodingIssue>();
            int limit=Math.min(16,bytes.length/16384);
            while(true) {
                buffer.clear();
                var result=decoder.decode(input,buffer,true);
                buffer.flip();recovered.append(buffer);
                if(result.isOverflow())continue;
                if(!result.isError())break;
                int damaged=result.length();
                // The JDK reports an illegal lead + ASCII punctuation as a two-byte
                // sequence. Preserve that independent punctuation instead of eating it.
                if(damaged==2) {
                    int next=bytes[input.position()+1]&255;
                    if(next<0x40 || next==0x7f)damaged=1;
                }
                if(issues.size()>=limit || input.position()+damaged>=bytes.length)
                    throw new IllegalStateException("文本编码损坏较多或文件不完整，未继续读取；原文件已保留");
                issues.add(new com.unifiedmedia.cms.organizer.spi.TextDocumentReader.DecodingIssue(input.position(),damaged));
                input.position(input.position()+damaged);recovered.append('\ufffd');
            }
            long han=recovered.codePoints().filter(c->Character.UnicodeScript.of(c)==Character.UnicodeScript.HAN).count();
            if(!issues.isEmpty() && han*4>=recovered.length()) {
                var content=checkedContent(recovered.toString(),StandardCharsets.UTF_8);
                return new Decoded(content.charset(),content.content(),List.copyOf(issues));
            }
        }
        throw new IllegalStateException("暂时无法读取此文本，系统自动识别未成功；原文件已保留，处理记录可供检查");
    }

    /** Legacy collection tools append a GB18030 footer to otherwise strict UTF-8 books. */
    private static Decoded utf8WithLegacyTail(byte[] bytes) {
        var input = ByteBuffer.wrap(bytes);
        var output = CharBuffer.allocate(8192);
        var decoder = StandardCharsets.UTF_8.newDecoder();
        java.nio.charset.CoderResult result;
        do {
            output.clear();
            result = decoder.decode(input, output, true);
        } while (result.isOverflow());
        if (!result.isError()) return null;
        int boundary = input.position();
        while (boundary > 0 && bytes[boundary - 1] != '\n' && bytes[boundary - 1] != '\r') boundary--;
        // Limit this fallback to a small appended section, never mixed chapters or a broken BOM.
        if (boundary < 4096 || bytes.length - boundary > Math.min(65536, bytes.length / 100)) return null;
        String head = strictDecode(java.util.Arrays.copyOfRange(bytes, 0, boundary), StandardCharsets.UTF_8);
        String tail = strictDecode(java.util.Arrays.copyOfRange(bytes, boundary, bytes.length), Charset.forName("GB18030"));
        if (head == null || tail == null) return null;
        long han = tail.codePoints().filter(c -> Character.UnicodeScript.of(c) == Character.UnicodeScript.HAN).count();
        if (han < Math.max(8, tail.length() / 5)) return null;
        // The working document is canonical UTF-8; raw bytes and their source hash stay unchanged.
        return checkedContent(head + tail, StandardCharsets.UTF_8);
    }

    private static Charset bomCharset(byte[] b) {
        if (b.length >= 4 && b[0] == 0 && b[1] == 0 && (b[2]&255)==254 && (b[3]&255)==255)
            return Charset.forName("UTF-32BE");
        if (b.length >= 4 && (b[0]&255)==255 && (b[1]&255)==254 && b[2]==0 && b[3]==0)
            return Charset.forName("UTF-32LE");
        if (b.length >= 3 && (b[0]&255)==239 && (b[1]&255)==187 && (b[2]&255)==191) return StandardCharsets.UTF_8;
        if (b.length >= 2 && (b[0]&255)==255 && (b[1]&255)==254) return StandardCharsets.UTF_16LE;
        if (b.length >= 2 && (b[0]&255)==254 && (b[1]&255)==255) return StandardCharsets.UTF_16BE;
        return null;
    }

    /** Detect ASCII-heavy BOM-less UTF-16 before mistaking its NUL bytes for padding. */
    private static Charset bomlessUnicode(byte[] bytes) {
        int pairs = Math.min(bytes.length / 2, 4096);
        if (pairs < 2 || bytes.length % 2 != 0) return null;
        int evenZero = 0, oddZero = 0;
        for (int i = 0; i < pairs; i++) {
            if (bytes[2*i] == 0) evenZero++;
            if (bytes[2*i+1] == 0) oddZero++;
        }
        if (oddZero * 4 >= pairs * 3 && evenZero * 10 < pairs) return StandardCharsets.UTF_16LE;
        if (evenZero * 4 >= pairs * 3 && oddZero * 10 < pairs) return StandardCharsets.UTF_16BE;
        return null;
    }

    private static Decoded checked(byte[] bytes, Charset charset) {
        String decoded = strictDecode(bytes, charset);
        if (decoded == null)
            throw new IllegalStateException("文本读取未成功，文件可能不完整；原文件已保留，处理记录可供检查");
        return checkedContent(decoded, charset);
    }

    private static String strictDecode(byte[] bytes, Charset charset) {
        try {
            return charset.newDecoder().onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT).decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException e) {
            return null;
        }
    }

    private static Decoded checkedContent(String decoded, Charset charset) {
        String content = decoded.startsWith("\uFEFF") ? decoded.substring(1) : decoded;
        // Ignore non-display NUL padding in decoded text, never raw encoded bytes.
        // Real characters, paragraphs and source bytes remain unchanged.
        content = content.replace("\u0000", "");
        long controls=content.codePoints().filter(c -> c == 127 || (c < 32 && c != 9 && c != 10 && c != 12 && c != 13)).count();
        // Real legacy TXT books can contain isolated non-display control bytes.
        // Clean those only after strict decoding; dense control data is still rejected.
        if (controls * 1000 > content.length())
            throw new IllegalStateException("文件包含无法作为正文读取的数据；原文件已保留，处理记录可供检查");
        if(controls>0)content=content.replaceAll("[\\x01-\\x08\\x0B\\x0E-\\x1F\\x7F]", "");
        return new Decoded(charset, content);
    }
}
