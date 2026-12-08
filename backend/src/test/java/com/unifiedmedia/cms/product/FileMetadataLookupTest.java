package com.unifiedmedia.cms.product;
import com.unifiedmedia.cms.pipeline.core.*;
import com.unifiedmedia.cms.pipeline.spi.ScraperSearchProvider;
import com.unifiedmedia.cms.plugin.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;
class FileMetadataLookupTest {
 @Test void unrelatedProviderResultsAreNotPresentedAsPlausibleMatches(){
  var p=provider("a","BOOK");var unrelated=candidate("a","毒妇从良记","陌生作者",null);var similar=candidate("a","贤妻良妇","蓝_汐",null);
  when(search.search(eq(p),any())).thenReturn(List.of(unrelated,similar));
  assertThat(lookup.lookup(new FileMetadataLookup.Query("BOOK","《贤妻良妇》","蓝_汐",null,null)).candidates()).containsExactly(similar);
 }
 final SearchProviderRegistry providers=new SearchProviderRegistry();
 final SourceSearchService search=mock(SourceSearchService.class);
 final FileMetadataLookup lookup=new FileMetadataLookup(providers,search);
 ScraperSearchProvider provider(String source,String type){var p=mock(ScraperSearchProvider.class);when(p.getSource()).thenReturn(source);when(p.getLabel()).thenReturn(source);when(p.getSupportedMediaTypes()).thenReturn(Set.of(type));providers.register(p);return p;}
 ScraperSearchResult result(String source){var a=new AssetDraft();a.setTitle("候选");return new ScraperSearchResult(source,"one",null,a,new BookDetailDraft(),Map.of());}
 @Test void typeAndExplicitSourceAreRespected(){var book=provider("book","Book");var video=provider("video","Video");when(search.search(eq(book),any())).thenReturn(List.of(result("book")));assertThat(lookup.lookup(new FileMetadataLookup.Query("BOOK","候选","作者","book",2024)).candidates()).hasSize(1);verify(search,never()).search(eq(video),any());}
 @Test void oneFailurePreservesOtherSourceAndIsNotAnEmptySuccess(){var a=provider("a","BOOK");var b=provider("b","BOOK");when(search.search(eq(a),any())).thenThrow(new IllegalStateException("private-url"));when(search.search(eq(b),any())).thenReturn(List.of(result("b")));var outcome=lookup.lookup(new FileMetadataLookup.Query("BOOK","候选","",null,null));assertThat(outcome.candidates()).hasSize(1);assertThat(outcome.warnings()).hasSize(1).allMatch(w->!w.contains("private-url"));}
 @Test void internetAndForeignTypesNeverGetDispatched(){provider("book","BOOK");assertThatThrownBy(()->lookup.lookup(new FileMetadataLookup.Query("BOOK","书","","internet",null))).isInstanceOf(IllegalArgumentException.class);assertThat(lookup.lookup(new FileMetadataLookup.Query("VIDEO","片","",null,null)).candidates()).isEmpty();verifyNoInteractions(search);}
 @Test void emptyAndControlCharacterQueriesFailBeforeProviderAccess(){assertThatThrownBy(()->lookup.lookup(new FileMetadataLookup.Query("BOOK","","",null,null))).isInstanceOf(IllegalArgumentException.class);assertThatThrownBy(()->lookup.lookup(new FileMetadataLookup.Query("BOOK","a\nb","",null,null))).isInstanceOf(IllegalArgumentException.class);verifyNoInteractions(search);}
 ScraperSearchResult candidate(String source,String title,String author,Integer year){
  var a=new AssetDraft();a.setTitle(title);a.setPublishYear(year);
  if(author!=null)a.addCreator(CreatorRole.AUTHOR,author);
  return new ScraperSearchResult(source,UUID.randomUUID().toString(),null,a,new BookDetailDraft(),Map.of());
 }
 @Test void exactTitleOutranksSimilarTitleAcrossSources(){
  var a=provider("douban","BOOK");var b=provider("jjwxc","BOOK");
  var similar=candidate("douban","师尊请你离我远点","另一作者",null);
  var exact=candidate("jjwxc","师尊你离我远点","马甲随便穿",2020);
  when(search.search(eq(a),any())).thenReturn(List.of(similar));when(search.search(eq(b),any())).thenReturn(List.of(exact));
  assertThat(lookup.lookup(new FileMetadataLookup.Query("BOOK","师尊你离我远点","",null,null)).candidates()).containsExactly(exact,similar);
 }
 @Test void matchingAuthorThenYearBreakTitleTiesWithoutDroppingAlternatives(){
  var p=provider("a","BOOK");var wrong=candidate("a","同名书","另一作者",2024);
  var missing=candidate("a","同名书",null,2024);var older=candidate("a","同名书","ＡＢＣ",2020);
  var expected=candidate("a","同名书","abc",2024);
  when(search.search(eq(p),any())).thenReturn(List.of(wrong,missing,older,expected));
  assertThat(lookup.lookup(new FileMetadataLookup.Query("BOOK","同名书","ABC",null,2024)).candidates()).containsExactly(expected,older,missing,wrong);
 }
 @Test void noEvidenceDoesNotInventRankingAndNullTitlesAreSafe(){
  var p=provider("a","BOOK");var first=candidate("a",null,"甲",null);var second=candidate("a",null,"乙",null);
  when(search.search(eq(p),any())).thenReturn(List.of(first,second));
  assertThat(lookup.lookup(new FileMetadataLookup.Query("BOOK","","未匹配作者",null,null)).candidates()).containsExactly(first,second);
 }
 @Test void authorOnlySearchUsesAuthorEvidenceAndNotOtherCreatorRoles(){
  var p=provider("a","BOOK");var other=candidate("a","书甲",null,null);other.getAssetDraft().addCreator(CreatorRole.TRANSLATOR,"作者");
  var exact=candidate("a","书乙","作者",null);when(search.search(eq(p),any())).thenReturn(List.of(other,exact));
  assertThat(lookup.lookup(new FileMetadataLookup.Query("BOOK","","作者",null,null)).candidates()).containsExactly(exact,other);
 }
}
