package com.unifiedmedia.cms.pipeline.core;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
class AuthorProfilesTest {
    @Test void unsafeLinksAndMalformedFactsAreNotPublished() {
        var values=new ArrayList<Object>();
        for(String url:List.of("javascript:alert(1)","file:///tmp/a","https://secret@example.com/","//example.com/"))values.add(Map.of("name","作者","source","jjwxc","url",url));
        values.add(Map.of("name","作者","source","jjwxc","url","https://example.com/author/1","biography","有据简介"));
        assertEquals(1,AuthorProfiles.read(values).size());
        assertEquals("有据简介",AuthorProfiles.read(values).get(0).get("biography"));
    }
    @Test void sameHomepageFillsBiographyWithoutConflatingSimilarNames() {
        var base=Map.of("name","作者","source","jjwxc","url","https://example.com/author/1");
        var full=new LinkedHashMap<>(base);full.put("biography","公开介绍");
        assertEquals("公开介绍",AuthorProfiles.read(List.of(base,full)).get(0).get("biography"));
        assertNotEquals(AuthorProfiles.nameKey("小林"),AuthorProfiles.nameKey("小林二"));
        assertEquals(AuthorProfiles.nameKey("ＡＢＣ"),AuthorProfiles.nameKey("abc"));
    }
    @Test void complementaryFactsAreCombinedAndInvalidExtrasDropped() {
        var one=new LinkedHashMap<String,String>();one.put("name","作者");one.put("source","jjwxc");one.put("sourceId","123");one.put("url","https://www.jjwxc.net/oneauthor.php?authorid=123");one.put("biography","已有简介");
        var two=new LinkedHashMap<>(one);two.remove("biography");two.put("columnName","山海间");two.put("announcement","欢迎来看故事");two.put("favoriteCount","268");two.put("avatarUrl","https://static.jjwxc.net/portrait.png");two.put("profileVersion","jjwxc-author-2");
        var merged=AuthorProfiles.read(List.of(one,two)).get(0);
        assertEquals("已有简介",merged.get("biography"));assertEquals("山海间",merged.get("columnName"));assertEquals("268",merged.get("favoriteCount"));assertEquals(two.get("avatarUrl"),merged.get("avatarUrl"));assertEquals(two.get("profileVersion"),merged.get("profileVersion"));
        two.put("avatarUrl","javascript:alert(1)");two.put("favoriteCount","-1");two.put("announcement","x".repeat(8001));
        var invalid=AuthorProfiles.read(List.of(two)).get(0);assertFalse(invalid.containsKey("avatarUrl"));assertFalse(invalid.containsKey("favoriteCount"));assertFalse(invalid.containsKey("announcement"));
        two.put("sourceId","456");assertFalse(AuthorProfiles.read(List.of(one,two)).get(0).containsKey("columnName"));
    }
}
