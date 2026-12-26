package com.blog.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 互动与举报运营统计（interaction-service → admin-service，契约 v2.0）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class InteractionPlatformStatsDTO {

    private Long totalLikes;
    private Long totalFavorites;
    private Long totalFollows;
    private Long pendingReports;
}
