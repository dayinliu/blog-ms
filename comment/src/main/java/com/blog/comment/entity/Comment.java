package com.blog.comment.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 评论表（comment_db.comment，契约 v2.0）。deleted 走 MyBatis-Plus 逻辑删除。 */
@Data
@TableName("comment")
public class Comment {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long articleId;

    /** 顶级评论为 NULL。 */
    private Long parentId;

    /** 被回复的用户 ID（子回复展示 @昵称）；顶级评论为 NULL。 */
    private Long replyToUserId;

    private Long userId;

    private String content;

    /** PENDING / APPROVED / REJECTED（见 {@link CommentStatus}）。 */
    private String status;

    @TableLogic
    private Integer deleted;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
