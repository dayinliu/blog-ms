package com.blog.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 单篇文章当前用户点赞/收藏态及计数（契约 v2.0）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class InteractionStatusDTO {

    private Boolean liked;
    private Boolean favorited;
    private Long likeCount;
    private Long favoriteCount;
}
