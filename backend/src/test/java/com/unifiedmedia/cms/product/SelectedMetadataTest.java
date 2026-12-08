package com.unifiedmedia.cms.product;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.unifiedmedia.cms.pipeline.core.*;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class SelectedMetadataTest {
 @Test void selectedAuthorFactsSurviveSnapshotButUnrelatedExtrasDoNot()throws Exception{
  var draft=new AssetDraft();draft.setTitle("选定书名");draft.addCreator(CreatorRole.AUTHOR,"选定作者");
  var book=new BookDetailDraft();var profile=Map.of("name","选定作者","source","jjwxc","sourceId","123","url","https://www.jjwxc.net/oneauthor.php?authorid=123");
  book.setExtraData(Map.of("authorProfiles",List.of(profile),"privateUnused","not copied"));
  var selected=SelectedMetadata.from(new ScraperSearchResult("jjwxc","1",null,draft,book,Map.of()));
  var restored=mapper.readValue(mapper.writeValueAsString(selected),SelectedMetadata.class);
  assertThat(restored.fields().get("authorProfiles").value()).isEqualTo(List.of(profile));assertThat(restored.fields()).doesNotContainKeys("extraData","privateUnused");
 }
 final ObjectMapper mapper=new ObjectMapper();
 SelectedMetadata selection(){var a=new AssetDraft();a.setTitle("选定书名");a.addCreator(CreatorRole.AUTHOR,"选定作者");a.addExternalId("fixture","123",null);a.addRating("fixture",8.0,10.0,20L);return SelectedMetadata.from(new ScraperSearchResult("fixture","123",null,a,new BookDetailDraft(),Map.of()));}
 @Test void fieldsPreserveIdentityAndRatingShapeWithoutCreatingLocks()throws Exception{
  var result=mapper.readValue(mapper.writeValueAsString(selection()),SelectedMetadata.class);assertThat(result.fields()).containsKeys("title","author","creators","externalIds","ratings");assertThat(result.fields().values()).allMatch(f->!f.locked());
  var a=new AssetDraft();new com.unifiedmedia.cms.pipeline.sync.DefaultMetadataMergeStrategy().merge(a,new BookDetailDraft(),new EnrichmentResult("selected",result.fields()),Confidence.MEDIUM);
  assertThat(a.getAuthor()).isEqualTo("选定作者");assertThat(a.getPendingExternalIds()).singleElement().satisfies(id->assertThat(id.get("identifier")).isEqualTo("123"));assertThat(a.getPendingRatings()).singleElement().satisfies(r->assertThat(r.get("ratingValue")).isEqualTo(8.0));
 }
 BookSelectedMetadata.Result adopt(String hash) throws Exception {
  var file=VfsFile.builder().remotePath("/book.txt").contentHash("same".equals(hash)?"a".repeat(64):"b".repeat(64)).build();
  var snapshot=mapper.readValue(mapper.writeValueAsString(new BookSelectedMetadata.Snapshot("/book.txt","a".repeat(64),selection())),BookSelectedMetadata.Snapshot.class);
  return BookSelectedMetadata.adopt(snapshot,file,List.of(new EnrichmentResult("reader",Map.of(
    "title",FieldValue.of("旧标题",Confidence.HIGH),"language",FieldValue.of("zh",Confidence.HIGH)))),new ArtifactSourceRegistry());
 }
 @Test void selectedFieldsWinAndMissingFieldsStillUseFileInformation()throws Exception {
  var patch=adopt("same").metadata();
  assertThat(patch.fields().get("title").value()).isEqualTo("选定书名");
  assertThat(patch.fields().get("language").value()).isEqualTo("zh");
  assertThat(patch.fields().values()).allMatch(f->!f.locked());
 }
 @Test void changedFileStopsInsteadOfSilentlyUsingOldSelection(){
  assertThatThrownBy(()->adopt("changed")).hasMessageContaining("文件已变化");
 }
 @Test void missingCoverDoesNotFailSelection() throws Exception {
  var result=adopt("same");assertThat(result.cover()).isNull();assertThat(result.invalidCover()).isFalse();
  assertThat(result.metadata().fields()).containsKey("title");
 }
}
