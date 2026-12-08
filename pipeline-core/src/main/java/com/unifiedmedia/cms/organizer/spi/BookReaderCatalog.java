package com.unifiedmedia.cms.organizer.spi;

import com.unifiedmedia.cms.pipeline.core.MediaFormat;
import java.util.*;

/** Immutable format ownership snapshot; does not inspect node annotations or ports. */
public final class BookReaderCatalog {
    public record Entry(String pluginId,String version,BookReaderPlugin reader) {
        public Entry {
            if(pluginId==null||pluginId.isBlank()||version==null||version.isBlank())
                throw new IllegalArgumentException("Reader plugin identity is required");
            Objects.requireNonNull(reader);
        }
    }
    private final Map<MediaFormat,Entry> entries;
    public BookReaderCatalog(Collection<Entry> readers){
        var indexed=new EnumMap<MediaFormat,Entry>(MediaFormat.class);
        for(var entry:readers){
            var formats=Set.copyOf(entry.reader().formats());
            if(formats.isEmpty())throw new IllegalArgumentException("Reader must support a format");
            for(var format:formats)if(indexed.putIfAbsent(format,entry)!=null)
                throw new IllegalArgumentException("Multiple readers for format "+format);
        }
        entries=Map.copyOf(indexed);
    }
    public Set<MediaFormat> formats(){return entries.keySet();}
    public Entry require(MediaFormat format){
        var entry=entries.get(format);
        if(entry==null)throw new IllegalArgumentException("Unsupported book format: "+format);
        return entry;
    }
}
