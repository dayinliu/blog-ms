package com.blog.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 单条评论元信息（comment-service 内部接口，供举报与管理联动使用）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class CommentMetaDTO {

    private Long id;
    private Long articleId;
    private Long userId;
    private String contentSnippet;
    private String status;
}
