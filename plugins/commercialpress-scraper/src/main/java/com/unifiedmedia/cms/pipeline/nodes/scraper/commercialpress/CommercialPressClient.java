package com.unifiedmedia.cms.pipeline.nodes.scraper.commercialpress;
import com.unifiedmedia.cms.booksources.*;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.*;
import org.jsoup.Jsoup;
import org.jsoup.nodes.Element;
import java.util.*;

final class CommercialPressClient extends PublicationClient {
    private static final String BASE="https://www.cp.com.cn";
    CommercialPressClient(MetadataLookupCache cache,Runnable cancel,Fetcher fetcher){super("commercialpress",cache,cancel,fetcher);}
    protected Page searchPage(String title,String author,String isbn){
        if(BookIsbn.canonical(title)!=null)throw new IllegalArgumentException("商务印书馆请按书名或作者查询，再核对ISBN");
        var doc=Jsoup.parse(page(BASE+"/book/search.dhtml?"+(!title.isBlank()?"fenlei_text="+PublicNovelClient.query(title):"renwu="+PublicNovelClient.query(author)),null),BASE);
        var items=doc.select("#picture_list > li");if(items.isEmpty()&&!doc.text().contains("共有 0个")&&!doc.text().contains("共有0个"))throw PublicNovelClient.invalid();
        var books=new ArrayList<Book>();
        for(var item:items){var link=item.selectFirst(".lb h2 a");if(link==null)throw PublicNovelClient.invalid();String url=link.absUrl("href"),id=url.substring(url.lastIndexOf('/')+1).replaceFirst("\\.html$","");
            String name=link.text().replaceFirst("\\s*/\\s*共[0-9]+册$","");var role=item.selectFirst(".lb .material script");books.add(new Book(id,name,url,role==null?List.of():names(role),List.of(),null,null,Edition.empty(),List.of(),List.of()));}
        var pagination=doc.selectFirst("#pagination");String text=pagination==null?"":pagination.text();var count=java.util.regex.Pattern.compile("共有\\s*([0-9]+)个").matcher(text);
        return new Page(books,count.find()&&Integer.parseInt(count.group(1))>books.size());
    }
    protected Book detailPage(String id){
        if(id==null||!id.matches("[A-Za-z0-9_-]{1,80}"))throw new IllegalArgumentException("商务印书馆书目标识无效");
        String url=BASE+"/book/"+id+".html";var doc=Jsoup.parse(page(url,null),BASE);var title=doc.selectFirst(".new_text h1");var facts=doc.selectFirst(".price_bot");if(title==null||facts==null)throw PublicNovelClient.invalid();
        var roles=facts.select(".zuozhe script");List<String> authors=roles.isEmpty()?List.of():names(roles.get(0)),translators=roles.size()<2?List.of():names(roles.get(1));
        String isbn=null,date=null,price=null;Integer pages=null;var notes=new LinkedHashMap<String,String>();
        for(var line:facts.select("li")){
            String text=line.text();var isbnMatch=java.util.regex.Pattern.compile("ISBN[：:]\\s*([0-9Xx-]+)").matcher(text);if(isbnMatch.find())isbn=BookIsbn.canonical(isbnMatch.group(1));
            var pageMatch=java.util.regex.Pattern.compile("页数[：:]\\s*([0-9]{1,6})页").matcher(text);if(pageMatch.find())pages=Integer.parseInt(pageMatch.group(1));
            var dateMatch=java.util.regex.Pattern.compile("出版时间[：:]\\s*([0-9]{4}年[0-9]{1,2}月)").matcher(text);if(dateMatch.find())date=date(dateMatch.group(1));
            var printMatch=java.util.regex.Pattern.compile("本印时间[：:]\\s*([0-9]{4}年[0-9]{1,2}月)").matcher(text);if(printMatch.find())notes.put("printingDate",printMatch.group(1));
            var editionMatch=java.util.regex.Pattern.compile("版次[：:]\\s*([0-9]+)").matcher(text);if(editionMatch.find())notes.put("edition",editionMatch.group(1));
        }
        var money=doc.selectFirst(".book_pic .price,.book_pic .price_top");if(money!=null)price=money.text();
        var image=doc.selectFirst(".book_pic .img img");var summary=doc.selectFirst("#nrjj_jianjie");
        return new Book(id,title.ownText().strip(),url,authors,translators,summary==null?null:summary.wholeText().strip(),image==null?null:image.absUrl("src"),
                new Edition(isbn,"商务印书馆",date,pages,null,price,notes),List.of(),facts.select("a[href*='ztc=']").eachText());
    }
    private static List<String> names(Element script){
        var match=java.util.regex.Pattern.compile("(?s)^\\s*zith2\\((['\"])(.*?)\\1\\)\\s*;?\\s*$").matcher(script.data());if(!match.matches())throw PublicNovelClient.invalid();
        var result=new ArrayList<String>();for(String person:match.group(2).split(",")){String[] fields=person.split("\\|",-1);if(fields.length>=2&&!fields[1].isBlank())result.add(PublicNovelClient.plain(fields[1]).replace('•','·'));}return List.copyOf(result);
    }
}
