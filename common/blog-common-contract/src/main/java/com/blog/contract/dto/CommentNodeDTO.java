package com.blog.contract.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import lombok.Data;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/** 评论节点（树形，契约 v2.0）。 */
@Data
@JsonInclude(JsonInclude.Include.NON_NULL)
public class CommentNodeDTO {

    private Long id;
    private Long articleId;
    private Long parentId;
    private Long userId;
    private String username;
    private String nickname;
    private String avatarUrl;
    private Long replyToUserId;
    private String replyToNickname;
    private String content;
    private String status;
    private LocalDateTime createdAt;
    private List<CommentNodeDTO> children = new ArrayList<>();
}
