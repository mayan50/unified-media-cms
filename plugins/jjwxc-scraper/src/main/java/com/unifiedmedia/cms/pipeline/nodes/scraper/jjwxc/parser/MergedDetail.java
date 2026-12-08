package com.unifiedmedia.cms.pipeline.nodes.scraper.jjwxc.parser;

import java.math.BigDecimal;
import java.util.*;

/**
 * 合并后的详情数据容器。
 * <p>
 * PC 页和 wap 页的解析结果都写入同一个 MergedDetail。
 * extra 用于存放源站特色字段（签约状态、视角、立意等），最终写入 BookDetail.extraData。
 */
public class MergedDetail {

    private String title;
    private String summary;
    private String coverUrl;
    private List<String> authors = new ArrayList<>();
    private List<String> tags = new ArrayList<>();
    private String completionStatus;
    private String oneLineSummary;
    private String genre;
    private Long wordCount;
    private String mainCharacters;
    private String supportingCharacters;
    private Double rating;
    private Integer ratingCount;
    private String publishDate;
    private List<ReviewItem> reviews = new ArrayList<>();

    // ── 正规化字段（可入库到标准列） ──
    private String seriesName;

    // ── 源站特色字段（写入 BookDetail.extraData） ──
    /** 签约状态，如"已签约"、"未签约" */
    private String signingStatus;
    /** 作品视角，如"女主视角"、"主受视角" */
    private String perspective;
    /** 立意，作者自述的创作立意 */
    private String theme;

    /** 源站特色字段暂存，传递到 BookDetail.extraData */
    private final Map<String, String> extra = new LinkedHashMap<>();

    // ── 评论项 ──
    public static class ReviewItem {
        private final String nickname;
        private final int score;
        private final String comment;
        private final String date;
        private final String avatarUrl;

        @com.fasterxml.jackson.annotation.JsonCreator
        public ReviewItem(@com.fasterxml.jackson.annotation.JsonProperty("nickname") String nickname,
                          @com.fasterxml.jackson.annotation.JsonProperty("score") int score,
                          @com.fasterxml.jackson.annotation.JsonProperty("comment") String comment,
                          @com.fasterxml.jackson.annotation.JsonProperty("date") String date,
                          @com.fasterxml.jackson.annotation.JsonProperty("avatarUrl") String avatarUrl) {
            this.nickname = nickname;
            this.score = score;
            this.comment = comment;
            this.date = date;
            this.avatarUrl = avatarUrl;
        }

        public String getNickname() { return nickname; }
        public int getScore() { return score; }
        public String getComment() { return comment; }
        public String getDate() { return date; }
        public String getAvatarUrl() { return avatarUrl; }

        @Override
        public String toString() {
            return nickname + "(" + score + "★) " + (comment != null ? comment : "");
        }
    }

    // ── getter/setter ──

    public String getTitle() { return title; }
    public void setTitle(String title) { this.title = title; }

    public String getSummary() { return summary; }
    public void setSummary(String summary) { this.summary = summary; }

    public String getCoverUrl() { return coverUrl; }
    public void setCoverUrl(String coverUrl) { this.coverUrl = coverUrl; }

    public List<String> getAuthors() { return authors; }
    public void addAuthor(String author) {
        if (author != null && !author.isBlank()) this.authors.add(author.trim());
    }

    public List<String> getTags() { return tags; }
    public void addTag(String tag) {
        if (tag != null && !tag.isBlank()) this.tags.add(tag.trim());
    }

    public String getCompletionStatus() { return completionStatus; }
    public void setCompletionStatus(String completionStatus) { this.completionStatus = completionStatus; }

    public String getOneLineSummary() { return oneLineSummary; }
    public void setOneLineSummary(String oneLineSummary) { this.oneLineSummary = oneLineSummary; }

    public String getGenre() { return genre; }
    public void setGenre(String genre) { this.genre = genre; }

    public Long getWordCount() { return wordCount; }
    public void setWordCount(Long wordCount) { this.wordCount = wordCount; }

    public String getMainCharacters() { return mainCharacters; }
    public void setMainCharacters(String mainCharacters) { this.mainCharacters = mainCharacters; }

    public String getSupportingCharacters() { return supportingCharacters; }
    public void setSupportingCharacters(String supportingCharacters) { this.supportingCharacters = supportingCharacters; }

    public Double getRating() { return rating; }
    public void setRating(Double rating) { this.rating = rating; }

    public Integer getRatingCount() { return ratingCount; }
    public void setRatingCount(Integer ratingCount) { this.ratingCount = ratingCount; }

    public String getPublishDate() { return publishDate; }
    public void setPublishDate(String publishDate) { this.publishDate = publishDate; }

    public List<ReviewItem> getReviews() { return reviews; }
    public void addReview(ReviewItem review) { this.reviews.add(review); }

    public String getSeriesName() { return seriesName; }
    public void setSeriesName(String seriesName) { this.seriesName = seriesName; }

    public String getSigningStatus() { return signingStatus; }
    public void setSigningStatus(String signingStatus) { this.signingStatus = signingStatus; }

    public String getPerspective() { return perspective; }
    public void setPerspective(String perspective) { this.perspective = perspective; }

    public String getTheme() { return theme; }
    public void setTheme(String theme) { this.theme = theme; }

    public Map<String, String> getExtra() { return extra; }
    public void putExtra(String key, String value) {
        if (value != null && !value.isBlank()) extra.put(key, value);
    }
}
