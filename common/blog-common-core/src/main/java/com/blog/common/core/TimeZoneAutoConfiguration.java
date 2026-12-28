package com.blog.common.core;

import org.springframework.boot.autoconfigure.AutoConfiguration;

import java.time.ZoneId;
import java.util.TimeZone;

/**
 * 统一所有后端微服务 JVM 默认时区，避免容器（Alpine/Linux）默认 UTC 导致
 * LocalDateTime.now() 与北京时间相差 8 小时。
 */
@AutoConfiguration
public class TimeZoneAutoConfiguration {

    public TimeZoneAutoConfiguration() {
        String tz = System.getenv("TZ");
        if (tz == null || tz.isBlank()) {
            tz = "Asia/Shanghai";
        }
        TimeZone.setDefault(TimeZone.getTimeZone(ZoneId.of(tz.trim())));
    }
}
