package com.unifiedmedia.cms.content;

import com.unifiedmedia.cms.pipeline.fetch.RemoteArtifactDownloader;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import java.nio.file.Path;
import java.util.Map;

/** One bounded download/type-check/temporary lease for work and task source adoption. */
@Service @RequiredArgsConstructor
public class SourceImagePreparation {
    private final RemoteArtifactDownloader downloader;
    private static final Map<String,String> EXTENSIONS=Map.of("image/jpeg","jpg","image/png","png",
            "image/webp","webp","image/gif","gif","image/bmp","bmp","image/tiff","tiff");

    public Prepared fetch(String url) {
        String host=java.net.URI.create(url).getHost();
        var downloaded=host!=null && (host.equalsIgnoreCase("doubanio.com")||host.toLowerCase(java.util.Locale.ROOT).endsWith(".doubanio.com"))
                ?downloader.downloadWithReferrer(url,java.net.URI.create("https://book.douban.com/"))
                :downloader.download(url);
        try {
            String mime=new org.apache.tika.Tika().detect(downloaded.tempFile());
            String extension=EXTENSIONS.get(mime);
            if(extension==null) throw new IllegalArgumentException("来源封面不是可用图片，本次未修改资料");
            var dimensions=CoverImageDimensions.inspect(downloaded.tempFile());
            return new Prepared(downloaded.tempFile(),mime,extension,dimensions);
        } catch(RuntimeException failure) {
            downloader.deleteTempFile(downloaded.tempFile());throw failure;
        } catch(java.io.IOException unreadable) {
            downloader.deleteTempFile(downloaded.tempFile());throw new IllegalArgumentException("来源封面无法读取，本次未修改资料");
        }
    }

    public final class Prepared implements AutoCloseable {
        private final Path file;
        private final String mime,extension;
        private final java.util.Optional<CoverImageDimensions> dimensions;
        private boolean closed;
        private Prepared(Path file,String mime,String extension,java.util.Optional<CoverImageDimensions> dimensions) {
            this.file=file;this.mime=mime;this.extension=extension;this.dimensions=dimensions;
        }
        public Path file() {if(closed)throw new IllegalStateException("来源图片临时资源已释放");return file;}
        public String extension() {return extension;}
        public String mime() {return mime;}
        public java.util.Optional<CoverImageDimensions> dimensions() {return dimensions;}
        @Override public void close() {if(!closed){closed=true;downloader.deleteTempFile(file);}}
        @Override public String toString() {return "PreparedSourceImage{mime="+mime+", closed="+closed+"}";}
    }
}
