package com.unifiedmedia.cms.content.cover;

import com.unifiedmedia.cms.plugin.*;
import java.util.*;

public final class CoverPluginFixture {
    private static final java.net.URLClassLoader loader;
    static {
        try {
            loader=new java.net.URLClassLoader(new java.net.URL[]{java.nio.file.Path.of("../plugins/text-cover/target/text-cover-1.2.0.jar").toAbsolutePath().toUri().toURL()},CoverPluginFixture.class.getClassLoader());
            Runtime.getRuntime().addShutdownHook(new Thread(()->{try{loader.close();}catch(java.io.IOException ignored){}}));
        }catch(Exception invalid){throw new ExceptionInInitializerError(invalid);}
    }
    public static Pf4jPluginManager images(){
        try {
            var image=(com.unifiedmedia.cms.organizer.spi.BookImagePlugin)loader.loadClass("com.unifiedmedia.cms.plugins.textcover.TextCoverImagePlugin").getConstructor().newInstance();
            var manager=org.mockito.Mockito.mock(Pf4jPluginManager.class);
            org.mockito.Mockito.when(manager.captureBookImages()).thenReturn(Map.of(image.recipeId(),new Pf4jPluginManager.ImageCapability("text-cover","1.1.0",image)));
            return manager;
        } catch(Exception invalid) { throw new IllegalStateException("独立图片插件夹具不可用",invalid); }
    }
    public static BookCoverRenderer renderer(){return new BookCoverRenderer(images());}
}
