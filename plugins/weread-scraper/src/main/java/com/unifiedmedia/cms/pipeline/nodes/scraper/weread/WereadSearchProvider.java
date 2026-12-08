package com.unifiedmedia.cms.pipeline.nodes.scraper.weread;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension public final class WereadSearchProvider extends PublicationSearchProvider {
 public WereadSearchProvider(){this(PublicationClient::fetch);}
 WereadSearchProvider(PublicationClient.Fetcher fetcher){super("weread","WereadMetadataSource","微信读书出版书","从一到无穷大",false,(cache,cancel)->new WereadClient(cache,cancel,fetcher));}
}
