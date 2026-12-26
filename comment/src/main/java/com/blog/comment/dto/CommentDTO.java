package com.blog.comment.dto;

import com.blog.comment.entity.Comment;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 发表评论的响应体（契约 v1.0：POST /api/v1/comment → CommentDTO）。
 * 契约未给出 CommentDTO 字段定义（缺口），按 CommentNodeDTO 的语义取最小集合并附上作者名。
 */
@Data
public class CommentDTO {

    private Long id;
    private Long articleId;
    private Long parentId;
    private Long userId;
    private String username;
    private String content;
    private String status;
    private LocalDateTime createdAt;

    public static CommentDTO from(Comment comment, String username) {
        CommentDTO dto = new CommentDTO();
        dto.setId(comment.getId());
        dto.setArticleId(comment.getArticleId());
        dto.setParentId(comment.getParentId());
        dto.setUserId(comment.getUserId());
        dto.setUsername(username);
        dto.setContent(comment.getContent());
        dto.setStatus(comment.getStatus());
        dto.setCreatedAt(comment.getCreatedAt());
        return dto;
    }
}
