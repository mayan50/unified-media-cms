package com.unifiedmedia.cms.pipeline.mapper;

import com.unifiedmedia.cms.entity.BookDetail;
import com.unifiedmedia.cms.entity.MediaDetail;
import com.unifiedmedia.cms.pipeline.core.BookDetailDraft;
import com.unifiedmedia.cms.pipeline.core.MediaDetailDraft;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.util.HashSet;

/**
 * 媒体详情草稿 <-> 实体 双向映射器。
 * <p>
 * 通过 {@code instanceof} 向下转型处理多态详情映射。
 * 新增媒介类型时在此加分支即可。
 */
@Component
public class MediaDetailDraftMapper {

    /** Human adoption writes supplied values directly; null still means not supplied, not full correction. */
    public void mergeManualDraftToEntity(MediaDetailDraft draft, MediaDetail managedDetail) {
        if (!(draft instanceof BookDetailDraft book) || !(managedDetail instanceof BookDetail entity))
            throw new IllegalArgumentException("人工采用的资料类型不匹配");
        if (book.getSubtitle()!=null) entity.setSubtitle(book.getSubtitle());
        if (book.getPublisher()!=null) entity.setPublisher(book.getPublisher());
        if (book.getLanguage()!=null) entity.setLanguage(book.getLanguage());
        if (book.getCompletionStatus()!=null) entity.setCompletionStatus(book.getCompletionStatus());
        if (book.getSeriesName()!=null) entity.setSeriesName(book.getSeriesName());
        if (book.getPages()!=null) entity.setPages(book.getPages());
        if (book.getWordCount()!=null) entity.setWordCount(book.getWordCount());
        if (book.getChapterCount()!=null) entity.setChapterCount(book.getChapterCount());
        if (book.getSeriesNumber()!=null) entity.setSeriesNumber(book.getSeriesNumber());
        if (book.getTotalBooks()!=null) entity.setTotalBooks(book.getTotalBooks());
        if (book.getRating()!=null) entity.setRating(book.getRating());
        var extras=new java.util.HashMap<String,Object>(entity.getExtraData()==null ? java.util.Map.of() : entity.getExtraData());
        if (book.getPublishedDate()!=null && !book.getPublishedDate().isBlank()) {
            String date=book.getPublishedDate().trim();
            try {
                entity.setPublishedDate(date.length()>=10 ? LocalDate.parse(date.substring(0,10))
                        : date.length()==7 ? java.time.YearMonth.parse(date).atDay(1)
                        : java.time.Year.parse(date).atDay(1));
            } catch (java.time.DateTimeException invalid) { throw new IllegalArgumentException("出版日期格式不合法"); }
            extras.put("publishedDateText",date);
        }
        if (book.getExtraData()!=null) extras.putAll(book.getExtraData());
        entity.setExtraData(extras);
        if (book.getLockedFields()!=null) entity.getLockedFields().addAll(book.getLockedFields());
    }

    /**
     * 阶段 1：将 Draft 合并到受管态实体（保护 Smart Setter）。
     */
    public void mergeDraftToEntity(MediaDetailDraft draft, MediaDetail managedDetail) {
        if (draft instanceof BookDetailDraft bookDraft && managedDetail instanceof BookDetail bookEntity) {
            if (bookDraft.getSubtitle() != null) bookEntity.updateSubtitle(bookDraft.getSubtitle());
            if (bookDraft.getPublisher() != null) bookEntity.updatePublisher(bookDraft.getPublisher());
            if (bookDraft.getLanguage() != null) bookEntity.updateLanguage(bookDraft.getLanguage());
            if (bookDraft.getCompletionStatus() != null) bookEntity.updateCompletionStatus(bookDraft.getCompletionStatus());
            if (bookDraft.getSeriesName() != null) bookEntity.updateSeriesName(bookDraft.getSeriesName());
            if (bookDraft.getPages() != null) bookEntity.updatePages(bookDraft.getPages());
            if (bookDraft.getWordCount() != null) bookEntity.updateWordCount(bookDraft.getWordCount());
            if (bookDraft.getChapterCount() != null) bookEntity.updateChapterCount(bookDraft.getChapterCount());
            if (bookDraft.getSeriesNumber() != null) bookEntity.updateSeriesNumber(bookDraft.getSeriesNumber());
            if (bookDraft.getTotalBooks() != null) bookEntity.updateTotalBooks(bookDraft.getTotalBooks());
            if (bookDraft.getRating() != null) bookEntity.updateRating(bookDraft.getRating());
            if (bookDraft.getPublishedDate() != null && !bookDraft.getPublishedDate().isBlank()) {
                try {
                    String dateStr = bookDraft.getPublishedDate().trim();
                    // 支持多种格式：yyyy-MM-dd HH:mm:ss / yyyy-MM-dd / yyyy-MM
                    if (dateStr.length() >= 10) {
                        bookEntity.updatePublishedDate(LocalDate.parse(dateStr.substring(0, 10)));
                    } else if (dateStr.length() >= 7) {
                        bookEntity.updatePublishedDate(LocalDate.parse(dateStr.substring(0, 7) + "-01"));
                    }
                } catch (Exception ignored) {}
            }
            // 源站特色字段 → BookDetail.extraData (JSONB)
            if (bookDraft.getExtraData() != null && !bookDraft.getExtraData().isEmpty()) {
                bookEntity.getExtraData().putAll(bookDraft.getExtraData());
            }
        }
    }

    /**
     * 阶段 2：将实体最新状态拍成快照回写 Draft。
     * 使用 Direct setter 绕过 Smart Setter（Entity 重建时字段已存在，Smart Setter 会拒绝写入）。
     */
    public MediaDetailDraft createDraftFromEntity(MediaDetail entity) {
        if (entity instanceof BookDetail bookEntity) {
            BookDetailDraft draft = new BookDetailDraft();
            draft.setSubtitleDirect(bookEntity.getSubtitle());
            draft.setPublisherDirect(bookEntity.getPublisher());
            draft.setPublishedDateDirect(bookEntity.getPublishedDate() != null ? bookEntity.getPublishedDate().toString().substring(0, 7) : null);
            draft.setLanguageDirect(bookEntity.getLanguage());
            draft.setPagesDirect(bookEntity.getPages());
            draft.setWordCountDirect(bookEntity.getWordCount());
            draft.setChapterCountDirect(bookEntity.getChapterCount());
            draft.setSeriesNameDirect(bookEntity.getSeriesName());
            draft.setSeriesNumberDirect(bookEntity.getSeriesNumber());
            draft.setTotalBooksDirect(bookEntity.getTotalBooks());
            draft.setCompletionStatusDirect(bookEntity.getCompletionStatus());
            draft.setRatingDirect(bookEntity.getRating());
            draft.setExtraData(bookEntity.getExtraData());
            // ★ REQ-202606-L: 从 BookDetail 实体读取 lockedFields
            draft.setLockedFields(bookEntity.getLockedFields() != null
                    ? new HashSet<>(bookEntity.getLockedFields()) : new HashSet<>());
            return draft;
        }
        return null;
    }
}
