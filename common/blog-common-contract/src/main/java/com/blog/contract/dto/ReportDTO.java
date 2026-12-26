package com.blog.contract.dto;

import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 内容举报详情（契约 v2.0）。 */
@Data
@NoArgsConstructor
public class ReportDTO {

    private Long id;
    private Long reporterId;
    private String reporterName;
    private String targetType;
    private Long targetId;
    private String targetTitle;
    private String targetSnippet;
    private Long targetAuthorId;
    private String targetAuthorName;
    private String reasonType;
    private String reasonDetail;
    private String status;
    private LocalDateTime claimedAt;
    private String handleAction;
    private String handleNote;
    private Long handlerId;
    private LocalDateTime handledAt;
    private LocalDateTime createdAt;
}
