package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.document.epub.EpubDocumentCodec;
import org.jsoup.Jsoup;
import org.jsoup.parser.Parser;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.zip.*;

/** Removes tool-generated volatility; every rewritten anchor retains its references. */
final class CalibreEpubSnapshot {
    static void write(Path source,Path target,String sourceHash)throws IOException {
        write(source,target,sourceHash,false);
    }
    static void write(Path source,Path target,String sourceHash,boolean pdfInput)throws IOException {
        var entries=new TreeMap<String,byte[]>();
        long remaining=EpubDocumentCodec.MAX_PACKAGE_BYTES;
        try(var zip=new ZipFile(source.toFile())) {
            for(var entry:zip.stream().filter(e->!e.isDirectory()).toList()) {
                try(var stream=zip.getInputStream(entry)) {
                    byte[] bytes=stream.readNBytes((int)Math.min(Integer.MAX_VALUE,remaining+1));
                    remaining-=bytes.length;
                    if(remaining<0)throw new IOException("转换后的图书包超过大小限制");
                    entries.put(entry.getName(),bytes);
                }
            }
        }
        var replacements=new LinkedHashMap<String,String>();
        Pattern generated=Pattern.compile("\\bid=\"([A-Z0-9]+-[0-9a-f]{32})\"");
        for(var entry:entries.entrySet()) {
            String name=entry.getKey();
            if(name.endsWith(".opf")) {
                var xml=Jsoup.parse(new String(entry.getValue(),StandardCharsets.UTF_8),"",Parser.xmlParser());
                for(var meta:xml.getElementsByTag("meta"))if("calibre:timestamp".equals(meta.attr("name")))meta.remove();
                var id=xml.getElementById("uuid_id");
                if(id!=null) {
                    String stable=UUID.nameUUIDFromBytes(sourceHash.getBytes(StandardCharsets.UTF_8)).toString();
                    replacements.put(id.text(),stable);id.text(stable);
                }
                xml.outputSettings().prettyPrint(false);
                entry.setValue(xml.outerHtml().getBytes(StandardCharsets.UTF_8));
            }
            if(name.endsWith(".html")||name.endsWith(".xhtml")) {
                var matcher=generated.matcher(new String(entry.getValue(),StandardCharsets.UTF_8));
                while(matcher.find())replacements.putIfAbsent(matcher.group(1),"cms-anchor-"+replacements.size());
            }
            if(pdfInput&&name.endsWith(".ncx")) {
                var xml=Jsoup.parse(new String(entry.getValue(),StandardCharsets.UTF_8),"",Parser.xmlParser());
                for(var point:xml.getElementsByTag("navPoint"))
                    if(!point.id().isBlank())replacements.putIfAbsent(point.id(),"cms-navigation-"+replacements.size());
            }
        }
        try(var zip=new ZipOutputStream(Files.newOutputStream(target))) {
            byte[] mime=entries.remove("mimetype");
            if(mime==null)throw new IOException("转换后的图书包缺少类型声明");
            var first=new ZipEntry("mimetype");first.setTime(0);first.setMethod(ZipEntry.STORED);first.setSize(mime.length);
            var crc=new CRC32();crc.update(mime);first.setCrc(crc.getValue());zip.putNextEntry(first);zip.write(mime);zip.closeEntry();
            for(var entry:entries.entrySet()) {
                String name=entry.getKey();byte[] bytes=entry.getValue();
                if(name.endsWith(".opf")||name.endsWith(".ncx")||name.endsWith(".xhtml")||name.endsWith(".html")) {
                    String text=new String(bytes,StandardCharsets.UTF_8);
                    for(var replacement:replacements.entrySet())text=text.replace(replacement.getKey(),replacement.getValue());
                    if(pdfInput&&(name.endsWith(".xhtml")||name.endsWith(".html"))) {
                        var xml=Jsoup.parse(text,"",Parser.xmlParser());
                        // The PDF reflow engine uses its temporary input path as the HTML title.
                        for(var title:xml.select("head > title"))title.text("正文");
                        xml.forEachNode(node->{
                            if(node instanceof org.jsoup.nodes.TextNode value) {
                                StringBuilder normalized=new StringBuilder();
                                value.getWholeText().codePoints().forEach(code->{
                                    if(code>=0x2F00&&code<=0x2FD5)
                                        normalized.append(java.text.Normalizer.normalize(Character.toString(code),java.text.Normalizer.Form.NFKC));
                                    else normalized.appendCodePoint(code);
                                });
                                value.text(normalized.toString());
                            }
                        });
                        xml.outputSettings().prettyPrint(false);text=xml.outerHtml();
                    }
                    bytes=text.getBytes(StandardCharsets.UTF_8);
                }
                var item=new ZipEntry(name);item.setTime(0);zip.putNextEntry(item);zip.write(bytes);zip.closeEntry();
            }
        }
    }
}
