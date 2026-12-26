package com.blog.article.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

/** 文章-标签关联（article_tag_rel 表，契约 v1.0，复合主键 tag_id+article_id）。 */
@Data
@TableName("article_tag_rel")
public class ArticleTagRel {

    private Long tagId;

    private Long articleId;
}
