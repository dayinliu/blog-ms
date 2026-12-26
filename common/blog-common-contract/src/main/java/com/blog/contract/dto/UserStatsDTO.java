package com.blog.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** 用户运营统计（user-service → admin-service，契约 v2.0）。 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class UserStatsDTO {

    private Long totalUsers;
    private Long bannedUsers;
    private Long newUsers7d;
}
