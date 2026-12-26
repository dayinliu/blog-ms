package com.blog.interaction.dto;

import lombok.Data;

/** 举报处置请求（契约 v2.0 §3.3，admin-service 透传）。 */
@Data
public class ReportHandleRequest {

    /** RESOLVED / DISMISSED。 */
    private String status;

    /** 处置动作：DISMISS/TAKEDOWN_ARTICLE/HIDE_COMMENT/BAN_USER/TAKEDOWN_AND_BAN/HIDE_AND_BAN。 */
    private String handleAction;

    /** 管理员处理备注。 */
    private String handleNote;

    /** 抢占令牌（由 admin-service 抢占后透传，用于条件校验防迟到请求错乱结单）。 */
    private String claimToken;
}
