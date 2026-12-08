package com.unifiedmedia.cms.pipeline.nodes.processing;

import com.unifiedmedia.cms.organizer.spi.BookReaderPlugin;
import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;

/** Python/OCR remains inside the format plugin; the host stores only its validated package. */
final class PdfTool {
    private static final Pattern OCR_PROGRESS_LINE=Pattern.compile("OCR进度\\s+(\\d+)/(\\d+)");
    static Path python(){return Path.of(System.getenv().getOrDefault("CMS_PDF_PYTHON","/nonexistent/cms-pdf-python"));}
    static boolean available(){return Files.isExecutable(python());}
    static void run(Path script,Path source,Path target,Path text,Path metadata,String language,com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata exportMetadata,Runnable cancellation)throws IOException {
        run(script,source,target,text,metadata,language,"auto",exportMetadata,cancellation,BookReaderPlugin.ReadProgress.NOOP);
    }
    static void run(Path script,Path source,Path target,Path text,Path metadata,String language,String ocrMode,com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata exportMetadata,Runnable cancellation)throws IOException {
        run(script,source,target,text,metadata,language,ocrMode,exportMetadata,cancellation,BookReaderPlugin.ReadProgress.NOOP);
    }
    static void run(Path script,Path source,Path target,Path text,Path metadata,String language,String ocrMode,com.unifiedmedia.cms.pipeline.payload.ResolvedMetadata exportMetadata,Runnable cancellation,BookReaderPlugin.ReadProgress progress)throws IOException {
        if(!available())throw new IOException("未安装本地PDF组件");
        var effectiveProgress=progress==null?BookReaderPlugin.ReadProgress.NOOP:progress;
        try(var resource=PdfTool.class.getResourceAsStream("/book-tools/pdf_tool.py")) {
            if(resource==null)throw new IOException("PDF组件缺少处理程序");Files.copy(resource,script,StandardCopyOption.REPLACE_EXISTING);
        }
        requireDiskBudget(source,target);
        List<String> command=new ArrayList<>(List.of(python().toString(),script.toString(),source.toString(),target.toString()));
        if(text!=null){command.addAll(List.of("--text",text.toString(),"--metadata",metadata.toString(),"--ocr-language",language,"--ocr-mode",ocrMode));}
        if(exportMetadata!=null) {
            var values=new LinkedHashMap<String,String>();
            for(String key:List.of("title","author","summary","publisher","language","publishedDate","isbn","translator")) {
                var field=exportMetadata.fields().get(key);values.put(key,field==null?null:Objects.toString(field.value(),null));
            }
            new com.fasterxml.jackson.databind.ObjectMapper().writeValue(metadata.toFile(),values);
            command.addAll(List.of("--export-metadata",metadata.toString()));
        }
        Path stderrLog=text==null?null:Files.createTempFile(target.getParent(),"pdf-tool-stderr-",".log");
        try {
            int status;
            try {
                status=BookToolProcess.run(command,Map.of(),cancellation,30,stderrLog,
                        stderrLog==null?null:line->parseOcrProgressLine(line,effectiveProgress));
            } catch(IOException failure) {
                String message=String.valueOf(failure.getMessage());
                if(message.contains("超时")&&stderrLog!=null)throw new IOException("本地图书处理超时（30分钟）"+progressOf(stderrLog));
                throw failure;
            }
            if(status==12)throw new IOException("PDF已加密，无法读取");
            if(status!=0||!Files.isRegularFile(target)||Files.size(target)==0)throw new IOException(classifiedFailure(status,stderrLog));
        } finally {
            if(stderrLog!=null)Files.deleteIfExists(stderrLog);
        }
    }

    static void parseOcrProgressLine(String line,BookReaderPlugin.ReadProgress progress) {
        if(line==null||progress==null)return;
        String cleaned=line.replaceAll("\\e\\[[0-9;]*m","").trim();
        var match=OCR_PROGRESS_LINE.matcher(cleaned);
        if(!match.find())return;
        try {
            int completed=Integer.parseInt(match.group(1));
            int total=Integer.parseInt(match.group(2));
            if(total>0&&completed>=0&&completed<=total)progress.report("OCR",completed,total);
        } catch(NumberFormatException ignored) {}
    }

    /** The workspace already holds a source copy; the searchable PDF and packaged output each approach source size again. */
    private static void requireDiskBudget(Path source,Path target)throws IOException {
        long needed=Files.size(source)*2;
        long usable=Files.getFileStore(target.getParent()).getUsableSpace();
        if(usable<needed)throw new IOException("磁盘空间不足：当前可用"+(usable>>20)+"MiB，PDF处理约需"+(needed>>20)+"MiB（源副本、可搜索PDF与打包产物），请清理后重试");
    }

    private static String classifiedFailure(int status,Path stderrLog)throws IOException {
        String tail=stderrTail(stderrLog);
        if(tail.contains("No space left on device")||tail.contains("[Errno 28]"))
            return "磁盘空间不足，PDF处理中途写盘失败；请清理磁盘空间后重试";
        var component=firstMatch(tail,"ModuleNotFoundError","ImportError","OSError:");
        if(component!=null)
            return "本地OCR组件不完整（"+component+"）；请重新安装PDF Python环境（rapidocr、onnxruntime、pypdfium2）";
        if(tail.isBlank())
            return "PDF处理失败（进程退出码"+status+"，无错误输出）；可能是文件损坏或内存不足";
        String clipped=tail.length()>400?tail.substring(tail.length()-400):tail;
        return "PDF处理失败（退出码"+status+"）："+clipped.replaceAll("\\s+"," ").trim();
    }

    private static String firstMatch(String tail,String...needles) {
        for(String line:tail.split("\n",0))for(String needle:needles)
            if(line.contains(needle))return line.trim().length()>200?line.trim().substring(0,200):line.trim();
        return null;
    }

    private static String progressOf(Path stderrLog) {
        String progress=firstMatchReverse(stderrTail(stderrLog),"OCR进度 ");
        return progress==null?"":"，"+progress.trim();
    }

    private static String firstMatchReverse(String tail,String needle) {
        String best=null;for(String line:tail.split("\n",0))if(line.contains(needle))best=line;
        return best;
    }

    private static String stderrTail(Path stderrLog) {
        if(stderrLog==null)return "";
        try(var channel=FileChannel.open(stderrLog,StandardOpenOption.READ)) {
            long size=channel.size();long start=Math.max(0,size-4096);
            var buffer=java.nio.ByteBuffer.allocate((int)(size-start));
            channel.position(start);channel.read(buffer);buffer.flip();
            String tail=new String(buffer.array(),0,buffer.remaining(),StandardCharsets.UTF_8);
            return tail.replaceAll("\\e\\[[0-9;]*m","");
        } catch(IOException unreadable) {
            return "";
        }
    }
}
