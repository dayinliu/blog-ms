package com.blog.search.entity;

import com.blog.contract.dto.ArticleIndexDTO;
import com.blog.contract.event.ArticleEvent;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import org.springframework.data.annotation.Id;
import org.springframework.data.elasticsearch.annotations.DateFormat;
import org.springframework.data.elasticsearch.annotations.Document;
import org.springframework.data.elasticsearch.annotations.Field;
import org.springframework.data.elasticsearch.annotations.FieldType;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 搜索索引文档（契约 v2.0）：索引 article_v1（别名 article）。
 * <p>文章主键 Long 以字符串形式存入 ES {@code @Id}（ES 文档 id 只支持字符串）。</p>
 *
 * <p>v2.0 扩展：补齐作者画像（authorId/authorNickname/authorAvatar）与互动数
 * （viewCount/likeCount）及发布时间 publishedAt。ArticleEvent 不携带阅读/点赞数，
 * 事件驱动写入按 0 计，全量重建（reindex）时由 ArticleIndexDTO 回填真实值。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(indexName = "article_v1")
public class ArticleDocument {

    /** 文章 id（Long → String） */
    @Id
    private String id;

    @Field(type = FieldType.Text)
    private String title;

    @Field(type = FieldType.Text)
    private String summary;

    @Field(type = FieldType.Text)
    private String content;

    @Field(type = FieldType.Keyword)
    private String coverUrl;

    @Field(type = FieldType.Long)
    private Long authorId;

    @Field(type = FieldType.Keyword)
    private String authorName;

    @Field(type = FieldType.Keyword)
    private String authorNickname;

    @Field(type = FieldType.Keyword)
    private String authorAvatar;

    @Field(type = FieldType.Long)
    private Long categoryId;

    @Field(type = FieldType.Keyword)
    private String categoryName;

    @Field(type = FieldType.Keyword)
    private List<String> tags;

    @Field(type = FieldType.Long)
    private Long viewCount;

    @Field(type = FieldType.Long)
    private Long likeCount;

    /** LocalDateTime 无时区偏移，必须使用 date_hour_minute_second 格式避免 OffsetSeconds 异常 */
    @Field(type = FieldType.Date, format = DateFormat.date_hour_minute_second)
    private LocalDateTime updatedAt;

    @Field(type = FieldType.Date, format = DateFormat.date_hour_minute_second)
    private LocalDateTime publishedAt;

    /** 文章事件 → 索引文档（PUBLISHED/UPDATED 幂等覆盖写） */
    public static ArticleDocument from(ArticleEvent event) {
        return ArticleDocument.builder()
                .id(event.getId() == null ? null : String.valueOf(event.getId()))
                .title(event.getTitle())
                .summary(event.getSummary())
                .content(event.getContent())
                .coverUrl(event.getCoverUrl())
                .authorId(event.getAuthorId())
                .authorName(event.getAuthorName())
                .authorNickname(event.getAuthorNickname())
                .authorAvatar(event.getAuthorAvatar())
                .categoryId(event.getCategoryId())
                .categoryName(event.getCategoryName())
                .tags(event.getTags() == null ? List.of() : event.getTags())
                .viewCount(0L)
                .likeCount(0L)
                .updatedAt(event.getUpdatedAt())
                .publishedAt(event.getPublishedAt())
                .build();
    }

    /** article-service 全量拉取的索引条目 → 索引文档 */
    public static ArticleDocument from(ArticleIndexDTO dto) {
        return ArticleDocument.builder()
                .id(dto.getId() == null ? null : String.valueOf(dto.getId()))
                .title(dto.getTitle())
                .summary(dto.getSummary())
                .content(dto.getContent())
                .coverUrl(dto.getCoverUrl())
                .authorId(dto.getAuthorId())
                .authorName(dto.getAuthorName())
                .authorNickname(dto.getAuthorNickname())
                .authorAvatar(dto.getAuthorAvatar())
                .categoryId(dto.getCategoryId())
                .categoryName(dto.getCategoryName())
                .tags(dto.getTags() == null ? List.of() : dto.getTags())
                .viewCount(dto.getViewCount() == null ? 0L : dto.getViewCount())
                .likeCount(dto.getLikeCount() == null ? 0L : dto.getLikeCount())
                .updatedAt(dto.getUpdatedAt())
                .publishedAt(dto.getPublishedAt())
                .build();
    }
}
