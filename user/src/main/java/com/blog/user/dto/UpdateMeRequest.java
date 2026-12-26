package com.blog.user.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/** 更新个人资料（契约 v1.0）：{nickname?, avatarUrl?, bio?}，null 字段不更新。 */
@Data
public class UpdateMeRequest {

    @Size(max = 50, message = "昵称最长 50 字符")
    private String nickname;

    @Size(max = 255, message = "头像地址最长 255 字符")
    private String avatarUrl;

    @Size(max = 255, message = "简介最长 255 字符")
    private String bio;
}
