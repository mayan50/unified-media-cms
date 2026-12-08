package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.organizer.spi.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.payload.*;
import com.unifiedmedia.cms.document.pdf.PdfBookPackage;
import org.pf4j.Extension;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

@Extension
public final class PdfBookReader implements BookReaderPlugin {
    private static final long MAX_METADATA_BYTES = 1024 * 1024;
    private static final ObjectMapper MAPPER = new ObjectMapper();
    @Override public Set<MediaFormat> formats(){return Set.of(MediaFormat.PDF);}
    @Override public boolean available(){return PdfTool.available();}
    @Override public BookPluginSettings settings(){return new BookPluginSettings("PdfBookReader",new com.unifiedmedia.cms.pipeline.spi.PluginConfigurationSpec(
            List.of(ConfigFieldDef.select("ocrMode","扫描页处理","自动识别扫描页",List.of("自动识别扫描页","保留原页（不识别）")),
                    ConfigFieldDef.select("ocrLanguage","扫描页识别语言","简体中文与英文",List.of("简体中文与英文","繁体中文与英文","英文"))),Set.of()));}
    public record PdfInfo(String title,String author,String summary,String publisher,String language,String publishedDate,String isbn,String translator,int pages,int ocrPages,List<Integer> unreadPages,List<String> warnings) {
        public PdfInfo {
            if(pages<1||ocrPages<0||ocrPages>pages)throw new IllegalArgumentException("PDF信息不合法");
            unreadPages=List.copyOf(unreadPages);warnings=List.copyOf(warnings);
            if(unreadPages.stream().anyMatch(page->page<1||page>pages))throw new IllegalArgumentException("PDF页码不合法");
        }
    }
    private record ReadReceipt(String packageHash, PdfInfo information) {}

    @Override public Result readBook(Input input)throws IOException {
        Objects.requireNonNull(input.workspace(),"A managed PDF workspace is required");
        long sourceBytes = Files.size(input.source());
        if(sourceBytes>PdfBookPackage.MAX_PACKAGE_BYTES)throw new IOException("PDF超过受管大小限制");
        String language=switch(Objects.toString(input.options().get("ocrLanguage"),"简体中文与英文")) {
            case "简体中文与英文" -> "chi_sim+eng";
            case "繁体中文与英文" -> "chi_tra+eng";
            case "英文" -> "eng";
            default -> throw new IllegalArgumentException("PDF识别语言不合法");
        };
        String ocrMode=switch(Objects.toString(input.options().get("ocrMode"),"自动识别扫描页")) {
            case "自动识别扫描页" -> "auto";
            case "保留原页（不识别）" -> "preserve";
            default -> throw new IllegalArgumentException("PDF扫描页处理方式不合法");
        };
        String key = input.expectedHash() == null ? UUID.randomUUID().toString() : DigestUtil.computeBytesHash(
                (input.expectedHash() + "\n" + language + "\n" + ocrMode).getBytes(StandardCharsets.UTF_8));
        String metadataName = "pdf-metadata-" + key + ".json";
        String packageName = "pdf-package-" + key + ".pdfbook";
        input.cancellation().run();
        if (input.expectedHash() != null) {
            var cached = reuse(input, metadataName, packageName, sourceBytes);
            if (cached.isPresent()) return cached.get();
        }

        var source=input.workspace().allocate("pdf-source-"+UUID.randomUUID()+".pdf");
        Files.copy(input.source(),source,StandardCopyOption.REPLACE_EXISTING);
        String hash=DigestUtil.computeContentHash(source);
        if(input.expectedHash()!=null&&!input.expectedHash().equals(hash))throw new IOException("PDF源文件校验不一致");
        var pdf=input.workspace().allocate("pdf-pages-"+UUID.randomUUID()+".pdf");
        var text=input.workspace().allocate("pdf-text-"+UUID.randomUUID()+".txt");
        var metadata=input.workspace().allocate(metadataName);
        var script=input.workspace().allocate("pdf-tool-"+UUID.randomUUID()+".py");
        PdfTool.run(script,source,pdf,text,metadata,language,ocrMode,null,input.cancellation(),input.progress());
        if(Files.size(metadata)>MAX_METADATA_BYTES||Files.size(text)>PdfBookPackage.MAX_TEXT_BYTES)throw new IOException("PDF提取结果超过大小限制");
        var info=MAPPER.readValue(metadata.toFile(),PdfInfo.class);
        String body=Files.readString(text,StandardCharsets.UTF_8);
        var archive=input.workspace().allocate(packageName);
        PdfBookPackage.write(pdf,body,archive);
        String packageHash = DigestUtil.computeContentHash(archive);
        if (input.expectedHash() != null) {
            try {
                MAPPER.writeValue(metadata.toFile(), new ReadReceipt(packageHash, info));
            } catch (IOException unavailable) {
                // 当前结果仍可使用。没有完整回执的工作文件不会在续跑时复用。
            }
        }
        return result(input, hash, Files.size(source), archive, packageHash, info, body);
    }

    private Optional<Result> reuse(Input input, String metadataName, String packageName, long sourceBytes) throws IOException {
        var metadata = input.workspace().find(metadataName);
        var archive = input.workspace().find(packageName);
        if (metadata.isEmpty() || archive.isEmpty()) return Optional.empty();
        String sourceHash = DigestUtil.computeContentHash(input.source());
        if (!input.expectedHash().equals(sourceHash)) throw new IOException("PDF源文件校验不一致");
        Path file = archive.get();
        try {
            if (Files.size(metadata.get()) > MAX_METADATA_BYTES) return Optional.empty();
            var receipt = MAPPER.readValue(metadata.get().toFile(), ReadReceipt.class);
            if (receipt.information() == null || !DigestUtil.computeContentHash(file).equals(receipt.packageHash()))
                return Optional.empty();
            String body = PdfBookPackage.readText(file);
            input.cancellation().run();
            return Optional.of(result(input, sourceHash, sourceBytes, file, receipt.packageHash(), receipt.information(), body));
        } catch (IOException unavailable) {
            return Optional.empty();
        }
    }

    private Result result(Input input, String hash, long sourceBytes, Path archive, String packageHash, PdfInfo info, String body)
            throws IOException {
        var reference=new BookPackageReference(packageHash,Files.size(archive),()->Files.newInputStream(archive));
        var fields=new LinkedHashMap<String,FieldValue>();
        fields.put("pages",FieldValue.of(info.pages(),Confidence.HIGH));
        if(info.title()!=null&&!info.title().isBlank())fields.put("title",FieldValue.of(info.title(),Confidence.HIGH));
        if(info.author()!=null&&!info.author().isBlank())fields.put("author",FieldValue.of(info.author(),Confidence.HIGH));
        var extra=new LinkedHashMap<String,String>();extra.put("summary",info.summary());extra.put("publisher",info.publisher());
        extra.put("language",info.language());extra.put("publishedDate",info.publishedDate());extra.put("isbn",info.isbn());extra.put("translator",info.translator());
        extra.forEach((key,value)->{if(value!=null&&!value.isBlank())fields.put(key,FieldValue.of(value,Confidence.HIGH));});
        return new Result(BookDocument.packaged(MediaFormat.PDF,input.fileName(),body,reference),hash,sourceBytes,null,fields,null,info.warnings());
    }
}
