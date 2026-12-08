package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.payload.ChapterCatalog;
import com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata;
import java.io.DataOutputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.List;

/** Identity of inputs actually consumed by each output, not a metadata cache. */
public final class ConversionInputIdentity {
    public static final String KEY = "conversion.inputHash";
    public static String forFormat(String format,String bodyHash,ChapterCatalog chapters,ResolvedMetadata metadata,String coverHash) {
        String identity="TXT".equals(format)?bodyHash:epub(bodyHash,chapters,metadata,coverHash);
        if("EPUB".equals(format))return identity;
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest((format+"-v1\n"+identity).getBytes(StandardCharsets.UTF_8)));
        } catch(java.security.NoSuchAlgorithmException impossible){throw new IllegalStateException(impossible);}
    }
    static final List<String> EPUB_METADATA_FIELDS=List.of("title", "author", "summary", "language", "publisher", "publishedDate", "isbn", "translator");
    private ConversionInputIdentity() { }

    public static String epub(String bodyHash, ChapterCatalog chapters, ResolvedMetadata metadata) {
        return epub(bodyHash,chapters,metadata,null);
    }

    public static String epub(String bodyHash, ChapterCatalog chapters, ResolvedMetadata metadata,String coverHash) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            try (var out = new DataOutputStream(new DigestOutputStream(OutputStream.nullOutputStream(), digest))) {
                text(out, "epub-catalog-v3"); // Preserve heading-only catalog entries in regenerated EPUBs.
                text(out, coverHash);
                text(out, bodyHash);
                for (String field : EPUB_METADATA_FIELDS) {
                    text(out, field);
                    var value = metadata.fields().get(field);
                    text(out, value == null ? null : String.valueOf(value.value()));
                }
                out.writeInt(chapters.chapters().size());
                for (var chapter : chapters.chapters()) {
                    text(out, chapter.title());out.writeInt(chapter.lineNumber());out.writeInt(chapter.charOffset());
                }
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (Exception failure) { throw new IllegalStateException("转换输入无法校验"); }
    }

    private static void text(DataOutputStream out, String value) throws java.io.IOException {
        if (value == null) { out.writeInt(-1); return; }
        byte[] bytes = value.getBytes(StandardCharsets.UTF_8);
        out.writeInt(bytes.length);out.write(bytes);
    }
}
