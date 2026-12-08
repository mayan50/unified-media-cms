package com.unifiedmedia.cms.plugin;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 测试侧插件目录唯一来源：直接读取 plugins/pom.xml reactor modules。 */
public final class PluginTestCatalog {

    private static final Path PLUGINS_DIR = Path.of("..", "plugins");
    private static final Pattern MODULE = Pattern.compile("<module>\\s*([^<]+?)\\s*</module>");

    private PluginTestCatalog() {
    }

    static Path pluginsDir() {
        return PLUGINS_DIR;
    }

    static List<String> moduleIds() throws IOException {
        String pom = Files.readString(PLUGINS_DIR.resolve("pom.xml"));
        Matcher matcher = MODULE.matcher(pom);
        java.util.ArrayList<String> ids = new java.util.ArrayList<>();
        while (matcher.find()) {
            ids.add(matcher.group(1).trim());
        }
        if (ids.isEmpty()) {
            throw new IllegalStateException("plugins/pom.xml 未声明任何 reactor module");
        }
        return List.copyOf(ids);
    }

    /** Build-matched, isolated runtime; never use or overwrite the developer's installed plugin directory. */
    public static Path stageBuiltPlugins(Path destination) throws IOException {
        Files.createDirectory(destination);
        // These directories are test-owned. Spring context failures must not leak every staged JAR.
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            try (var paths=Files.walk(destination)) {
                for(var path:paths.sorted(java.util.Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            } catch(IOException ignored) { /* A failed test still must preserve its original exception. */ }
        }, "staged-test-plugin-cleanup"));
        for(String id:moduleIds()) {
            var expected=new java.util.Properties();
            try(var stream=Files.newInputStream(PLUGINS_DIR.resolve(id).resolve("src/main/resources/plugin.properties"))){expected.load(stream);}
            var matches=new java.util.ArrayList<Path>();
            try(var paths=Files.list(PLUGINS_DIR.resolve(id).resolve("target"))) {
                for(var path:paths.filter(p->p.getFileName().toString().startsWith(id+"-")
                        &&p.toString().endsWith(".jar")&&!p.toString().endsWith("-sources.jar")&&!p.toString().endsWith("-tests.jar")).toList()) {
                    try(var jar=new java.util.jar.JarFile(path.toFile())) {
                        var entry=jar.getJarEntry("plugin.properties");if(entry==null)continue;
                        var actual=new java.util.Properties();try(var stream=jar.getInputStream(entry)){actual.load(stream);}
                        if(id.equals(actual.getProperty("plugin.id"))&&expected.getProperty("plugin.version").equals(actual.getProperty("plugin.version")))matches.add(path);
                    }
                }
            }
            if(matches.size()!=1)throw new IllegalStateException("插件 "+id+" 缺少唯一的当前版本构建包，请先构建插件模块");
            Files.copy(matches.get(0),destination.resolve(id+".jar"));
        }
        return destination;
    }
}
