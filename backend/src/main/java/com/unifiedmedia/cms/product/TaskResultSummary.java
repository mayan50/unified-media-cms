package com.unifiedmedia.cms.product;

import com.unifiedmedia.cms.entity.PipelineTask;
import com.unifiedmedia.cms.pipeline.core.*;
import java.util.*;

/** Explicit, bounded user-facing observations. Never serializes a draft, body, source URL or config. */
public final class TaskResultSummary {
    private TaskResultSummary() {}
    /** Called inside the fixed draft transaction, after its authoritative values have been accepted. */
    public static void captureCommitted(PipelineTask task,VfsFile input,AssetDraft asset,BookDetailDraft book) {
        Integer attempt=task.getCurrentAttemptNo();
        if(attempt==null||attempt<1)throw new IllegalStateException("任务缺少有效执行轮次");
        var result=new LinkedHashMap<String,Object>();
        result.put("attempt",attempt);
        if(input!=null) {
            text(result,"fileName",input.getFileName(),512);
            if(input.getFormat()!=null)result.put("format",input.getFormat().name());
            if(input.getSize()!=null&&input.getSize()>=0)result.put("fileSize",input.getSize());
        } else if(task.getResultSummary()!=null) {
            for(String field:List.of("fileName","format","fileSize")) {
                var value=task.getResultSummary().get(field);
                if(value!=null)result.put(field,value);
            }
        }
        result.putAll(describe(asset,book));
        if(task.getContentVersionId()!=null)result.put("savedContentVersionId",task.getContentVersionId().toString());
        var history=new LinkedHashMap<String,Map<String,Object>>();
        if(task.getResultSnapshots()!=null)history.putAll(task.getResultSnapshots());
        history.put(String.valueOf(attempt),Map.copyOf(result));
        task.setResultSnapshots(history);
    }

    private static Map<String,Object> describe(AssetDraft draft,BookDetailDraft book) {
        var result=new LinkedHashMap<String,Object>();
        if (draft != null) {
            if (!draft.isTitleProvisional()) text(result,"title",draft.getTitle(),512);
            text(result,"mediaType",draft.getMediaType(),40);
            text(result,"summary",draft.getSummary(),2000);
            var pending = draft.getPendingCreators().getOrDefault(CreatorRole.AUTHOR,List.of());
            var names = pending.isEmpty() ? draft.getCurrentCreators().getOrDefault(CreatorRole.AUTHOR,List.of()) : pending;
            var authors = names.stream().filter(Objects::nonNull).map(String::strip).filter(s->!s.isEmpty())
                    .map(s->s.substring(0,Math.min(s.length(),200))).distinct().limit(30).toList();
            if (!authors.isEmpty()) result.put("authors",authors);
        }
        if (book!=null) {
            if (book.getWordCount() != null && book.getWordCount() >= 0) result.put("wordCount",book.getWordCount());
            if (book.getChapterCount() != null && book.getChapterCount() >= 0) result.put("chapterCount",book.getChapterCount());
            text(result,"language",book.getLanguage(),40);
            text(result,"publisher",book.getPublisher(),300);
            text(result,"publishedDate",book.getPublishedDate(),40);
            text(result,"completionStatus",book.getCompletionStatus(),40);
            text(result,"subtitle",book.getSubtitle(),512);
            text(result,"seriesName",book.getSeriesName(),300);
            if(book.getPages()!=null) result.put("pages",book.getPages());
            if(book.getRating()!=null) result.put("rating",book.getRating());
            if(book.getSeriesNumber()!=null) result.put("seriesNumber",book.getSeriesNumber());
            if(book.getTotalBooks()!=null) result.put("totalBooks",book.getTotalBooks());
        }
        return Map.copyOf(result);
    }

    private static void text(Map<String,Object> out,String key,String value,int max) {
        if(value!=null && !value.isBlank()) {
            var safe=com.unifiedmedia.cms.security.SafeErrorSummaries.summarize(value.strip());
            out.put(key,safe.substring(0,Math.min(safe.length(),max)));
        }
    }
}
