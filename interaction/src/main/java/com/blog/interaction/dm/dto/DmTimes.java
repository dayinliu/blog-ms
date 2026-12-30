package com.blog.interaction.dm.dto;

import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** DM 时间工具：数据库/连接/JVM 统一 Asia/Shanghai，API 返回带 +08:00 的 ISO 8601。 */
public final class DmTimes {

    public static final ZoneId CN_ZONE = ZoneId.of("Asia/Shanghai");
    public static final ZoneOffset CN_OFFSET = ZoneOffset.ofHours(8);

    private DmTimes() {
    }

    /** 东八区当前 LocalDateTime。 */
    public static LocalDateTime nowCn() {
        return LocalDateTime.now(CN_ZONE);
    }

    /** 东八区当前 ISO 8601 字符串（+08:00）。 */
    public static String nowOffsetString() {
        return OffsetDateTime.now(CN_OFFSET).toString();
    }

    /** LocalDateTime（数据库 wall time，东八区）→ 带 +08:00 的 OffsetDateTime。 */
    public static OffsetDateTime toOffset(LocalDateTime at) {
        return at == null ? null : at.atOffset(CN_OFFSET);
    }
}
