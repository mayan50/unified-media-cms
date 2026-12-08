package com.unifiedmedia.cms.pipeline.nodes.processing;

import java.io.IOException;
import java.nio.file.*;
import java.util.*;

/** Shared local tool boundary for readers and exporters; no shell or remote service. */
final class CalibreTool {
    static Path executable() {
        String configured=System.getenv("CMS_EBOOK_CONVERT");
        if(configured!=null&&!configured.isBlank())return Path.of(configured).toAbsolutePath();
        for(String directory:System.getenv().getOrDefault("PATH","").split(java.io.File.pathSeparator)) {
            Path path=Path.of(directory,"ebook-convert");
            if(Files.isExecutable(path))return path;
        }
        return Path.of("/Applications/calibre.app/Contents/MacOS/ebook-convert");
    }
    static boolean available(){return Files.isExecutable(executable());}

    static void convert(Path source,Path target,List<String> options,Runnable cancellation) throws IOException {
        if(!available())throw new IOException("未安装本地 Calibre 转换工具");
        List<String> command=new ArrayList<>(List.of(executable().toString(),source.toString(),target.toString()));
        command.addAll(options);
        Path config=Files.createTempDirectory(target.getParent(),"calibre-");
        try {
            int status=BookToolProcess.run(command,Map.of("CALIBRE_CONFIG_DIRECTORY",config.toString(),"QT_QPA_PLATFORM","offscreen"),cancellation,10);
            if(status!=0||!Files.isRegularFile(target)||Files.size(target)==0)
                throw new IOException("转换失败：文件可能已加密、损坏或不受支持");
        } finally {
            try(var paths=Files.walk(config)) {
                for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }
}
