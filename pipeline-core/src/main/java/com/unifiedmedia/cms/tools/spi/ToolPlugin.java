package com.unifiedmedia.cms.tools.spi;

import com.unifiedmedia.cms.storage.spi.HashImport;
import org.pf4j.ExtensionPoint;
import java.util.*;

/** Standalone tools own input interpretation; the host owns connections, UI and job lifetime. */
public interface ToolPlugin extends ExtensionPoint {
    record Definition(String id,String name,String description,String storageCapability,String inputLabel,String example) {
        public Definition {
            if(id==null||!id.matches("[a-z][a-z0-9-]{1,79}")||name==null||name.isBlank()
                    ||description==null||inputLabel==null||example==null||!"HASH_IMPORT".equals(storageCapability))
                throw new IllegalArgumentException("工具声明无效");
        }
    }
    record Item(int line,String name,String directory,Map<String,String> values,String problem) {
        public Item {values=Map.copyOf(values);}
    }
    enum Status { IMPORTED,EXISTS,NEEDS_SOURCE,NOT_FOUND,CONFLICT,SKIPPED,INVALID,FAILED,UNKNOWN }
    record Result(Status status,String message,String path) { }
    @FunctionalInterface interface Storage {
        HashImport.Result importByHash(HashImport.Request request);
    }
    Definition definition();
    List<Item> parse(String text);
    Result execute(Item item,Storage storage);
}
