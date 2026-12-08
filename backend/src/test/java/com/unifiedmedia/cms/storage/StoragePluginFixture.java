package com.unifiedmedia.cms.storage;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import javax.tools.ToolProvider;
import java.nio.charset.StandardCharsets;
import com.unifiedmedia.cms.storage.spi.StorageProviderPlugin;

public final class StoragePluginFixture {
 private StoragePluginFixture(){}
 public static Path stage(Path plugins,String id,String type)throws Exception{
  Files.createDirectories(plugins);Path build=Files.createTempDirectory(plugins.getParent(),"storage-build-"),source=build.resolve("FixtureStorageDriver.java"),classes=Files.createDirectory(build.resolve("classes"));
  try{
   try(var input=StoragePluginFixture.class.getResourceAsStream("/storage-plugin/FixtureStorageDriver.java")){Files.writeString(source,new String(Objects.requireNonNull(input).readAllBytes(),StandardCharsets.UTF_8).replace("__TYPE__",type));}
   String cp=String.join(java.io.File.pathSeparator,List.of(Path.of(StorageProviderPlugin.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString(),Path.of(org.pf4j.ExtensionPoint.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString()));
   int result=ToolProvider.getSystemJavaCompiler().run(null,null,null,"-proc:none","-classpath",cp,"-d",classes.toString(),source.toString());if(result!=0)throw new IllegalStateException("独立存储插件编译失败");
   Path jar=plugins.resolve(id+".jar");try(var out=new JarOutputStream(Files.newOutputStream(jar))){
    put(out,"plugin.properties",("plugin.id="+id+"\nplugin.version=1.0.0\nplugin.provider=Fixture\nplugin.name=Fixture storage\nplugin.description=Independent storage contract fixture\n").getBytes(StandardCharsets.UTF_8));
    put(out,"META-INF/extensions.idx","fixture.FixtureStorageDriver\n".getBytes(StandardCharsets.UTF_8));
    try(var paths=Files.walk(classes)){for(Path file:paths.filter(Files::isRegularFile).toList())put(out,classes.relativize(file).toString().replace('\\','/'),Files.readAllBytes(file));}
   }return jar;
  }finally{try(var paths=Files.walk(build)){for(Path path:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(path);}}
 }
 private static void put(JarOutputStream jar,String path,byte[] bytes)throws Exception{jar.putNextEntry(new JarEntry(path));jar.write(bytes);jar.closeEntry();}
}
