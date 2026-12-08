package com.unifiedmedia.cms.service;
import com.unifiedmedia.cms.library.model.StoragePathRule;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.assertj.core.api.Assertions.*;
class StoragePathRuleSelectionTest {
    UUID library=UUID.randomUUID();
    StoragePathRule rule(UUID scope,String type,int priority,String value){return new StoragePathRule(UUID.randomUUID(),scope,type,priority,value);}
    @Test void libraryScopeWinsEvenAgainstHigherGlobalPriority(){
        assertThat(StorageRoutingService.selectTemplate(List.of(rule(null,"BOOK",999,"global"),rule(library,"ALL",-20,"local")),library,"BOOK")).isEqualTo("local");
    }
    @Test void typeSpecificityOnlyBreaksEqualPriority(){
        assertThat(StorageRoutingService.selectTemplate(List.of(rule(null,"ALL",5,"all"),rule(null,"BOOK",5,"book")),null,"BOOK")).isEqualTo("book");
        assertThat(StorageRoutingService.selectTemplate(List.of(rule(null,"ALL",6,"all"),rule(null,"BOOK",5,"book")),null,"BOOK")).isEqualTo("all");
    }
    @Test void unmatchedLocalAndOtherLibrariesFallBackToGlobal(){
        assertThat(StorageRoutingService.selectTemplate(List.of(rule(library,"COMIC",9,"comic"),rule(UUID.randomUUID(),"BOOK",99,"other"),rule(null,"ALL",0,"global")),library,"BOOK")).isEqualTo("global");
    }
    @Test void noMatchUsesWorkDirectoryAndFilename(){
        assertThat(StorageRoutingService.selectTemplate(List.of(),null,"BOOK")).isEqualTo(StorageRoutingService.DEFAULT_PATH);
    }
    @Test void previewVariablesKeepListsSortedAndNamesSafe(){
        var values=OutputPathContext.variables(Map.of("title","A/B","tags",List.of("z","a")),"book.txt",Map.of(),Map.of());
        var renderer=com.unifiedmedia.cms.support.PathRenderingTestSupport.renderer();
        assertThat(renderer.render("{{asset.title}}/{{asset.tags | first}}/{{material.fileName}}",values)).isEqualTo("A-B/a/book.txt");
        assertThatThrownBy(()->renderer.render("../{{asset.title}}",values)).isInstanceOf(IllegalArgumentException.class);
    }
    @Test void longFilenamesRetainTheirFormatExtension() {
        var values=OutputPathContext.variables(Map.of("title","Book"),"LongName".repeat(100)+".epub",Map.of(),Map.of());
        var renderer=com.unifiedmedia.cms.support.PathRenderingTestSupport.renderer();
        String path=renderer.render("{{material.fileName}}",values);
        assertThat(path).endsWith(".epub");assertThat(path.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).isLessThanOrEqualTo(240);
    }

}
