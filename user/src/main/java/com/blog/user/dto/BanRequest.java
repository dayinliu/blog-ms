package com.blog.user.dto;

import jakarta.validation.constraints.Size;
import lombok.Data;

/** 管理员封禁用户请求（契约 v2.0）：{reason}，原因可空（缺省落"违反社区规范"）。 */
@Data
public class BanRequest {

    @Size(max = 255, message = "封禁原因最长 255 字符")
    private String reason;
}
