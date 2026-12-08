package com.unifiedmedia.cms.pipeline.nodes.scraper.nlc;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension public final class NlcSearchProvider extends PublicationSearchProvider {
 public NlcSearchProvider(){this(NlcClient::fetchNlc);}
 NlcSearchProvider(PublicationClient.Fetcher fetcher){super("nlc","NlcMetadataSource","国家图书馆联合目录","从一到无穷大",true,(cache,cancel)->new NlcClient(cache,cancel,fetcher));}
}
