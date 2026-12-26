package com.blog.contract.event;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;

/** 举报处理结果事件（契约 v2.0）：routing key = report.handled。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class ReportEvent {

    private Long reportId;
    private Long reporterId;
    private String targetType;
    private Long targetId;
    private String status;
    private String handleAction;
    private String handleNote;
    private LocalDateTime occurredAt;
}
