package com.unifiedmedia.cms.pipeline.nodes.scraper.nlc;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension public final class NlcMetadataPlugin extends PublicationMetadataSource {
 public NlcMetadataPlugin(){this(NlcClient::fetchNlc);}
 NlcMetadataPlugin(PublicationClient.Fetcher fetcher){super("nlc","NlcMetadataSource","国家图书馆联合目录",false,(cache,cancel)->new NlcClient(cache,cancel,fetcher));}
}
