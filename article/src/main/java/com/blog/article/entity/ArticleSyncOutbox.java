package com.blog.article.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 文章事件事务发件箱表（article_db.article_sync_outbox，B3 保障发布/下架/删除事件零丢失）。 */
@Data
@TableName("article_sync_outbox")
public class ArticleSyncOutbox {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_SENT = "SENT";

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long articleId;

    private String routingKey;

    private String payloadJson;

    /** PENDING / SENT */
    private String status;

    private Integer retryCount;

    private LocalDateTime nextRetryAt;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
