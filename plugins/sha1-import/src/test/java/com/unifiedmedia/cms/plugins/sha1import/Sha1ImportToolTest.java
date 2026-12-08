package com.unifiedmedia.cms.plugins.sha1import;
import com.unifiedmedia.cms.tools.spi.ToolPlugin;
import com.unifiedmedia.cms.storage.spi.HashImport;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class Sha1ImportToolTest {
    final Sha1ImportTool tool=new Sha1ImportTool();
    static final String SHA="A".repeat(40);
    @Test void bomBlankLinesAndNestedDirectoriesKeepIdentity(){
        var items=tool.parse("\uFEFF115://中文.txt|136|"+SHA+"|"+SHA+"|文包|长篇\r\n\r\n");
        assertEquals(1,items.size());assertEquals("文包/长篇",items.get(0).directory());
        var result=tool.execute(items.get(0),request->{assertEquals("中文.txt",request.name());assertEquals(java.util.List.of("文包","长篇"),request.directories());return new HashImport.Result(HashImport.Status.IMPORTED,"/1/2");});
        assertEquals(ToolPlugin.Status.IMPORTED,result.status());assertEquals("/1/2",result.path());
    }
    @Test void invalidRowsAndZeroBytesDoNotInvokeStorage(){
        var items=tool.parse("garbage\n115://empty.txt|0|"+SHA+"|"+SHA+"\n115://bad.txt|3|"+SHA+"|"+SHA+"|..\n115://x.txt|-1|"+SHA+"|"+SHA);
        for(var item:items){var result=tool.execute(item,r->{fail("Invalid input performed storage I/O");return null;});assertTrue(java.util.Set.of(ToolPlugin.Status.INVALID,ToolPlugin.Status.SKIPPED).contains(result.status()));}
        assertEquals(ToolPlugin.Status.SKIPPED,tool.execute(items.get(1),null).status());
    }
    @Test void largeFilesAreNotPreemptivelyDeclaredUnusable(){
        var item=tool.parse("115://big.txt|2097152|"+SHA+"|"+SHA).get(0);
        assertNull(item.problem());assertEquals(ToolPlugin.Status.NEEDS_SOURCE,tool.execute(item,r->new HashImport.Result(HashImport.Status.NEEDS_SOURCE,null)).status());
    }
    @Test void duplicatesAndConflictsKeepDistinctResults(){
        var item=tool.parse("115://file.txt|5|"+SHA+"|"+SHA).get(0);
        assertEquals(ToolPlugin.Status.EXISTS,tool.execute(item,r->new HashImport.Result(HashImport.Status.EXISTS,"/1")).status());
        assertEquals(ToolPlugin.Status.CONFLICT,tool.execute(item,r->new HashImport.Result(HashImport.Status.CONFLICT,null)).status());
    }
}
