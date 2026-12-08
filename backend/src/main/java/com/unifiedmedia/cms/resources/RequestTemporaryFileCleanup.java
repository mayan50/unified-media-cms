package com.unifiedmedia.cms.resources;

import com.unifiedmedia.cms.pipeline.spi.TemporaryFileService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.HandlerInterceptor;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** HTTP 资源写出全部结束后释放；不能在第一个 Range 流关闭时删除底层文件。 */
@Configuration(proxyBeanMethods = false)
public class RequestTemporaryFileCleanup implements WebMvcConfigurer {
    private static final Logger log = LoggerFactory.getLogger(RequestTemporaryFileCleanup.class);
    private static final String ATTRIBUTE = RequestTemporaryFileCleanup.class.getName();
    private final TemporaryFileService temporaryFiles;

    public RequestTemporaryFileCleanup(TemporaryFileService temporaryFiles) {
        this.temporaryFiles = temporaryFiles;
    }

    public void releaseAfterResponse(HttpServletRequest request, Path file) {
        if (request == null) throw new IllegalArgumentException("HTTP request is required");
        ReleaseQueue queue;
        if (request.getAttribute(ATTRIBUTE) instanceof ReleaseQueue existing) queue = existing;
        else {
            queue = new ReleaseQueue();
            request.setAttribute(ATTRIBUTE, queue);
        }
        queue.files.add(file);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new HandlerInterceptor() {
            @Override
            public void afterCompletion(HttpServletRequest request, HttpServletResponse response,
                                        Object handler, Exception exception) {
                if (request.getAttribute(ATTRIBUTE) instanceof ReleaseQueue queue) {
                    for (Path file : queue.files) {
                        if (!temporaryFiles.releaseFile(file).complete())
                            log.warn("HTTP 临时副本清理失败，保留登记待重试");
                    }
                    request.removeAttribute(ATTRIBUTE);
                }
            }
        });
    }

    private static final class ReleaseQueue {
        private final List<Path> files = new ArrayList<>();
    }
}
