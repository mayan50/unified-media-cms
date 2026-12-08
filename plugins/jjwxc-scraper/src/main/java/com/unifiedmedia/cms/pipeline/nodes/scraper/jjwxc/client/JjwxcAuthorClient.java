package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.client;

import com.unifiedmedia.cms.pipeline.core.AuthorProfiles;
import com.unifiedmedia.cms.pipeline.spi.*;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.jsoup.Jsoup;
import java.util.*;

/** One public profile linked by the selected work. No author searches, book pagination or cookie forwarding. */
public final class JjwxcAuthorClient {
    public static final String PROFILE_VERSION="jjwxc-author-3";
    @FunctionalInterface public interface Fetcher {String fetch(String url) throws Exception;}
    private final MetadataLookupCache cache;
    private final Fetcher fetch;
    public JjwxcAuthorClient(MetadataLookupCache cache,Fetcher fetch){this.cache=cache;this.fetch=fetch;}

    public static String singleAuthor(List<String> names) {
        var unique=new LinkedHashMap<String,String>();
        if(names!=null)for(String name:names)if(name!=null&&!name.isBlank())unique.putIfAbsent(AuthorProfiles.nameKey(name),name.strip());
        return unique.size()==1?unique.values().iterator().next():null;
    }

    public Map<String,String> lookup(String name,String id) {
        var base=reference(name,id);if(base.isEmpty())return base;
        String url="https://www.jjwxc.net/oneauthor.php?authorid="+id;
        try {
            var json=new ObjectMapper();
            return cache.getOrLoad(new MetadataLookupCache.Lookup("jjwxc","detail",PROFILE_VERSION,Map.of("id",id,"name",name),name),
                    MetadataJsonCodecs.<Map<String,String>>of(json::writeValueAsString,
                            value->json.readValue(value,new com.fasterxml.jackson.core.type.TypeReference<Map<String,String>>(){}),
                            value->!AuthorProfiles.read(List.of(value)).isEmpty()),()->{
                        try {return parse(fetch.fetch(url),name,id);}
                        catch(Exception failure){throw new IllegalStateException("作者资料暂不可用");}
                    });
        }catch(RuntimeException unavailable){return base;}
    }
    public static Map<String,String> reference(String name,String id) {
        if(name==null||name.isBlank()||id==null||!id.matches("[0-9]{1,20}"))return Map.of();
        return Map.of("name",name,"source","jjwxc","sourceId",id,"url","https://www.jjwxc.net/oneauthor.php?authorid="+id);
    }
    public static Map<String,String> parse(String html,String name,String id) {
        if(html==null||html.length()>1024*1024)throw new IllegalArgumentException("作者页无效");
        MetadataSourceAccessGuard.check(html);
        var page=Jsoup.parse(html,"https://www.jjwxc.net/oneauthor.php?authorid="+id);
        boolean matched=page.select("[itemprop=name]").stream().anyMatch(e->AuthorProfiles.nameKey(name).equals(AuthorProfiles.nameKey(e.text())));
        if(!matched)throw new IllegalArgumentException("作者身份不符");
        var profile=new LinkedHashMap<String,String>();
        profile.put("name",name);profile.put("source","jjwxc");profile.put("sourceId",id);
        profile.put("url","https://www.jjwxc.net/oneauthor.php?authorid="+id);
        profile.put("profileVersion",PROFILE_VERSION);
        var intro=page.selectFirst("[itemprop=description]");
        if(intro!=null) {
            String biography=publicText(intro);
            if(!biography.isBlank()&&biography.length()<=8000&&!biography.matches("(?s)(该作者尚未|暂无|尚无).*(自我介绍|简介|介绍).*"))profile.put("biography",biography);
        }
        var title=java.util.regex.Pattern.compile("^"+java.util.regex.Pattern.quote(name)+"\\s*的专栏[:：](.+?)_晋江").matcher(page.title());
        if(title.find())putText(profile,"columnName",title.group(1),200);
        // Only the author card's own left-hand cell; never borrow a book cover, site logo or another person's image.
        var info=intro==null?null:intro.closest("td");
        var portrait=info==null?null:info.previousElementSibling();
        if(portrait!=null&&!portrait.tagName().equals("td"))portrait=null;
        org.jsoup.nodes.Element avatar=portrait==null?null:portrait.selectFirst("img");
        if(avatar==null)avatar=page.selectFirst("img.author-avatar, .author-avatar img");
        if(avatar!=null) {
            String address=AuthorProfiles.safeUrl(avatar.absUrl("src"));
            if(address!=null) {
                var uri=java.net.URI.create(address);String host=uri.getHost().toLowerCase(Locale.ROOT);
                if(host.equals("jjwxc.net")||host.endsWith(".jjwxc.net"))
                    profile.put("avatarUrl",address.replaceFirst("^http:","https:"));
            }
        }
        if(portrait!=null) {
            var favorites=java.util.regex.Pattern.compile("被收藏数\\s*[:：]\\s*([0-9,，]+)").matcher(portrait.text());
            if(favorites.find())putText(profile,"favoriteCount",favorites.group(1).replace(",","").replace("，",""),12);
        }
        for(var heading:page.select("strong"))if(heading.text().strip().equals("主人告示")) {
            var block=heading.closest("div");
            if(block!=null&&block!=intro&&!block.select("[itemprop=description]").contains(intro)) {
                var copy=block.clone();copy.select("strong").stream().filter(e->e.text().strip().equals("主人告示")).forEach(org.jsoup.nodes.Element::remove);
                putText(profile,"announcement",publicText(copy),8000);
            }
            break;
        }
        return Map.copyOf(profile);
    }
    private static void putText(Map<String,String> profile,String field,String text,int limit){text=text.strip();if(!text.isEmpty()&&text.length()<=limit)profile.put(field,text);}
    private static String publicText(org.jsoup.nodes.Element element) {
        var copy=element.clone();copy.select("script,style,noscript").remove();
        return copy.wholeText().replaceAll("[ \\t\\x0B\\f]+"," ").replaceAll(" *\\r?\\n *","\n").replaceAll("\\n{3,}","\n\n").strip();
    }
}
