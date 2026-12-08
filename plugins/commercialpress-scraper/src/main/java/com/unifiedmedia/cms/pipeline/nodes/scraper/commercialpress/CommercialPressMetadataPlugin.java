package com.unifiedmedia.cms.pipeline.nodes.scraper.commercialpress;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension public final class CommercialPressMetadataPlugin extends PublicationMetadataSource {
 public CommercialPressMetadataPlugin(){this(PublicationClient::fetch);}
 CommercialPressMetadataPlugin(PublicationClient.Fetcher fetcher){super("commercialpress","CommercialPressMetadataSource","商务印书馆",true,(cache,cancel)->new CommercialPressClient(cache,cancel,fetcher));}
}
