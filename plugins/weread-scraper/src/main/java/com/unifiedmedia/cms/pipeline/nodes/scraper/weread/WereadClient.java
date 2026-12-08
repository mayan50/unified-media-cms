package com.unifiedmedia.cms.pipeline.nodes.scraper.weread;
import com.fasterxml.jackson.databind.JsonNode;
import com.unifiedmedia.cms.booksources.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.jsoup.Jsoup;
import java.util.*;

final class WereadClient extends PublicationClient {
    private static final String BASE="https://weread.qq.com";
    WereadClient(MetadataLookupCache cache,Runnable cancel,Fetcher fetcher){super("weread",cache,cancel,fetcher);}
    protected String cacheContract(){return "publication-v2";}
    protected Page searchPage(String title,String author,String isbn){
        String query=!title.isBlank()?title:author;if(BookIsbn.canonical(query)!=null)throw new IllegalArgumentException("微信读书公开检索请使用书名或作者");
        var root=json(BASE+"/web/search/global?keyword="+PublicNovelClient.query(query),null);
        if(root.has("errCode"))throw new MetadataSourceException(MetadataSourceException.Reason.ACCESS_DENIED);
        if(!root.path("books").isArray()||!root.path("totalCount").canConvertToInt())throw PublicNovelClient.invalid();
        var books=new ArrayList<Book>();
        for(var item:root.path("books")){
            var data=item.path("bookInfo");if(data.path("ispub").asInt()!=1||data.path("type").asInt()!=0)continue;
            String link=data.path("readerLink").asText();var match=java.util.regex.Pattern.compile("^https://weread\\.qq\\.com/web/reader/([A-Za-z0-9]{16,64})$").matcher(link);if(!match.matches())throw PublicNovelClient.invalid();
            books.add(book(data,match.group(1)));
        }
        return new Page(books,root.path("hasMore").asInt()!=0||root.path("totalCount").asInt()>root.path("books").size());
    }
    protected Book detailPage(String id){
        if(id==null||!id.matches("[A-Za-z0-9]{16,64}"))throw new IllegalArgumentException("微信读书版本标识无效");
        var doc=Jsoup.parse(page(BASE+"/web/bookDetail/"+id,null));
        String prefix="window.__INITIAL_STATE__=";String state=doc.select("script").stream().map(element->element.data().strip()).filter(text->text.startsWith(prefix)).findFirst().orElseThrow(PublicNovelClient::invalid);
        // Read the literal JSON value; trailing page code is never evaluated.
        var root=parseJson(state.substring(prefix.length()));
        if(!id.equals(root.path("route").path("params").path("infoId").asText()))throw PublicNovelClient.invalid();
        var data=root.path("reader").path("bookInfo");if(data.path("ispub").asInt()!=1)throw PublicNovelClient.invalid();return book(data,id);
    }
    private static Book book(JsonNode data,String id){
        String title=first(data,"title"),author=first(data,"author"),translator=first(data,"translator");
        var credit=java.util.regex.Pattern.compile("^(.+?)\\s+著\\s+(.+?)\\s*译$").matcher(author==null?"":author);
        if(credit.matches()){author=credit.group(1);if(translator==null)translator=credit.group(2);}
        var categories=new LinkedHashSet<String>();for(var category:data.path("categories")){String name=category.path("title").asText();if(!name.isBlank())categories.addAll(Arrays.asList(name.split("-")));}
        String publisher=first(data,"publisher");String cover=first(data,"cover");
        // The exact cover URL supplied by the detail page is retained; no guessed large-image endpoints.
        return new Book(id,title,BASE+"/web/bookDetail/"+id,people(author),people(translator),first(data,"intro"),cover,
                new Edition(BookIsbn.canonical(first(data,"isbn")),publisher,date(first(data,"publishTime")),null,first(data,"language"),null,Map.of()),List.copyOf(categories),List.of());
    }
    private static List<String> people(String value){
        if(value==null)return List.of();
        return Arrays.stream(value.split(value.matches(".*[A-Za-z].*")?"[、;；]":"[、;；,，]")).map(name->java.text.Normalizer.normalize(name,java.text.Normalizer.Form.NFKC).replace('•','·').replaceFirst("^\\[[^\\[\\]]{1,4}\\]\\s*","").strip()).filter(name->!name.isBlank()).distinct().toList();
    }

}
