package com.unifiedmedia.cms.document.pdf;

import java.io.*;
import java.nio.charset.*;
import java.nio.file.*;
import java.util.zip.*;

/** Native pages plus a searchable text projection. This is not a reflowable EPUB. */
public final class PdfBookPackage {
    public static final long MAX_PACKAGE_BYTES=512L*1024*1024;
    public static final int MAX_TEXT_BYTES=64*1024*1024;
    private PdfBookPackage(){}
    public static void write(Path pdf,String text,Path target)throws IOException {
        byte[] bytes=text.getBytes(StandardCharsets.UTF_8);
        if(bytes.length>MAX_TEXT_BYTES||Files.size(pdf)>MAX_PACKAGE_BYTES-bytes.length)throw new IOException("PDF正文超过受管大小限制");
        try(var output=new ZipOutputStream(Files.newOutputStream(target))) {
            output.setLevel(Deflater.NO_COMPRESSION);
            var page=new ZipEntry("document.pdf");page.setTime(0);output.putNextEntry(page);Files.copy(pdf,output);output.closeEntry();
            var projection=new ZipEntry("text.txt");projection.setTime(0);output.putNextEntry(projection);output.write(bytes);output.closeEntry();
        }
    }
    public static String readText(Path archive)throws IOException {
        try(var zip=new ZipFile(archive.toFile())) {
            if(zip.size()!=2||zip.getEntry("document.pdf")==null||zip.getEntry("text.txt")==null)throw new IOException("PDF受管包结构不合法");
            try(var stream=zip.getInputStream(zip.getEntry("text.txt"))) {
                byte[] text=stream.readNBytes(MAX_TEXT_BYTES+1);
                if(text.length>MAX_TEXT_BYTES)throw new IOException("PDF文字超过大小限制");
                return StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).decode(java.nio.ByteBuffer.wrap(text)).toString();
            }
        }
    }
    public static void copyPdf(Path archive,Path target)throws IOException {
        try(var zip=new ZipFile(archive.toFile())) {
            var entry=zip.getEntry("document.pdf");
            if(zip.size()!=2||entry==null||entry.getSize()<1||entry.getSize()>MAX_PACKAGE_BYTES)throw new IOException("PDF受管包结构不合法");
            try(var source=zip.getInputStream(entry);var output=Files.newOutputStream(target)) {
                byte[] buffer=new byte[64*1024];long total=0;int count;
                while((count=source.read(buffer))!=-1){total+=count;if(total>MAX_PACKAGE_BYTES)throw new IOException("PDF超过大小限制");output.write(buffer,0,count);}
            }
        }
    }
}
