package com.unifiedmedia.cms.service;
import com.unifiedmedia.cms.content.AuthorProfileStore;
import com.unifiedmedia.cms.plugin.*;
import com.unifiedmedia.cms.dto.AssetSummaryDTO;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;
class AuthorServiceTest {
 @Test void delegatesExactAuthorScopeAndReturnsPageTotalWithoutReadingOtherWorks(){
  var library=mock(LibraryQueryService.class);var profiles=mock(AuthorProfileStore.class);var jdbc=mock(JdbcTemplate.class);
  var service=new AuthorService(library,profiles,jdbc,new ObjectMapper(),mock(Pf4jPluginManager.class),new PluginRuntimeGate());
  var work=AssetSummaryDTO.builder().id(UUID.randomUUID()).title("合著作品").authorNames(List.of("小林","山川")).build();
  when(library.search(any())).thenReturn(new LibraryQueryService.Page(List.of(work),45,1,30));
  when(jdbc.query(anyString(),any(RowMapper.class),any(),any())).thenReturn(List.of());
  var result=service.detail("小林",1,30);assertEquals(45,result.total());assertEquals(List.of(work),result.works());
  verify(library).search(argThat(q->q.author().equals("小林")&&q.type().equals("BOOK")&&q.page()==1&&q.size()==30));
  verifyNoInteractions(profiles);
 }
 @Test void rejectsBlankAuthorBeforeReadingDatabase(){
  var jdbc=mock(JdbcTemplate.class);var service=new AuthorService(mock(LibraryQueryService.class),mock(AuthorProfileStore.class),jdbc,new ObjectMapper(),mock(Pf4jPluginManager.class),new PluginRuntimeGate());
  assertThrows(IllegalArgumentException.class,()->service.detail(" "));verifyNoInteractions(jdbc);
 }
}
