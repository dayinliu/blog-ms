package com.blog.interaction.dto;

import lombok.Data;

/** 提交举报请求（契约 v2.0 §3.3）。 */
@Data
public class ReportCreateRequest {

    /** ARTICLE / COMMENT。 */
    private String targetType;

    private Long targetId;

    /** SPAM/ABUSE/ILLEGAL/PLAGIARISM/OTHER。 */
    private String reasonType;

    /** 补充说明（≤500 字，可空）。 */
    private String reasonDetail;
}
