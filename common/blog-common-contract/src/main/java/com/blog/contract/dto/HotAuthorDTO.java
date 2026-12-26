package com.blog.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 热门作者条目（首页右侧榜，契约 v2.0）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class HotAuthorDTO {

    private Long userId;
    private String username;
    private String nickname;
    private String avatarUrl;
    private String bio;
    private Long articleCount;
    private Long totalViews;
    private Long totalLikes;
    private Long followerCount;
    private Boolean followed;
}
