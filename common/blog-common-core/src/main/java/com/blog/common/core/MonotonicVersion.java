package com.blog.common.core;

import java.util.concurrent.atomic.AtomicLong;

/**
 * 进程内严格单调递增版本号生成器（基于毫秒时间戳，确保同毫秒并发事件亦具备严格序关系）。
 */
public final class MonotonicVersion {

    private static final AtomicLong LAST = new AtomicLong(0L);

    private MonotonicVersion() {
    }

    public static long next() {
        return LAST.updateAndGet(prev -> {
            long now = System.currentTimeMillis();
            return now > prev ? now : prev + 1L;
        });
    }
}
