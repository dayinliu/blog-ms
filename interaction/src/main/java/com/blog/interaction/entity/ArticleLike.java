package com.blog.interaction.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 文章点赞表（interaction_db.article_like，契约 v2.0 §2.6）。uk_user_article 保证一人一文一赞。 */
@Data
@TableName("article_like")
public class ArticleLike {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long userId;

    private Long articleId;

    /** 文章作者 ID（冗余，用于快速统计作者总获赞数）。 */
    private Long authorId;

    private LocalDateTime createdAt;
}
