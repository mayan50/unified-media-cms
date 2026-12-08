package com.unifiedmedia.cms.pipeline.nodes.scraper.commercialpress;
import com.unifiedmedia.cms.booksources.*;
import org.pf4j.Extension;
@Extension public final class CommercialPressSearchProvider extends PublicationSearchProvider {
 public CommercialPressSearchProvider(){this(PublicationClient::fetch);}
 CommercialPressSearchProvider(PublicationClient.Fetcher fetcher){super("commercialpress","CommercialPressMetadataSource","商务印书馆","从一到无穷大",false,(cache,cancel)->new CommercialPressClient(cache,cancel,fetcher));}
}
