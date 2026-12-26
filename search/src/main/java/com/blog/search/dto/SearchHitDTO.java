package com.blog.search.dto;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

/**
 * 搜索命中条目（契约 v2.0）：
 * {id,title,summary,coverUrl,categoryName,tags,createdAt,highlight,
 *  authorId,authorNickname,authorAvatar,viewCount,likeCount,publishedAt}。
 * <p>v2.0 扩展字段全部向后追加，v1.0 既有字段与语义不变；
 * highlight 为 ES 高亮片段：key=字段名（title/summary），value=按 {@code <em>...</em>} 包裹的片段列表；
 * 本次查询无命中高亮字段时为 null。createdAt 取索引 updatedAt 值（v1.0 兼容字段）。</p>
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SearchHitDTO {

    private Long id;
    private String title;
    private String summary;
    private String coverUrl;
    private String categoryName;
    private List<String> tags;
    /** 契约字段名 createdAt；索引中仅有 updatedAt，取其值 */
    private LocalDateTime createdAt;
    private Map<String, List<String>> highlight;

    // ---------- 契约 v2.0 扩展 ----------

    /** 作者用户 id（供前端跳转作者主页）。 */
    private Long authorId;
    private String authorNickname;
    private String authorAvatar;
    private Long viewCount;
    private Long likeCount;
    private LocalDateTime publishedAt;
}
