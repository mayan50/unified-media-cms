package com.unifiedmedia.cms.pipeline.nodes.scraper.weread;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension public final class WereadMetadataPlugin extends PublicationMetadataSource {
 public WereadMetadataPlugin(){this(PublicationClient::fetch);}
 WereadMetadataPlugin(PublicationClient.Fetcher fetcher){super("weread","WereadMetadataSource","微信读书出版书",true,(cache,cancel)->new WereadClient(cache,cancel,fetcher));}
}
