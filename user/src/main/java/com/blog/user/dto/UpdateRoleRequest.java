package com.blog.user.dto;

import jakarta.validation.constraints.NotBlank;
import lombok.Data;

/** 管理员调整角色（契约 v1.0）：{role} USER/ADMIN。 */
@Data
public class UpdateRoleRequest {

    @NotBlank(message = "role 不能为空")
    private String role;
}
