package com.blog.interaction.dm.job;

import com.blog.interaction.dm.dto.DmTimes;
import com.blog.interaction.dm.entity.DmOutbox;
import com.blog.interaction.dm.mapper.DmOutboxMapper;
import com.blog.interaction.dm.service.DmOutboxService;
import com.blog.interaction.dm.ws.DmWsEvent;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;

/**
 * 私信 outbox 投递任务（DM v1.0 §7.8）：
 * 短租约抢占待投递记录 → 发布 JSON {@link DmWsEvent} 至 Redis Pub/Sub {@code dm:events} →
 * 成功标记 {@code published_at}；失败指数退避（1/2/4/8/16/30 秒封顶 + ≤300ms 抖动）。
 * 事件仅携带 ID 与时间戳，绝无正文/图片/凭据。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class DmOutboxRelayJob {

    static final int BATCH_SIZE = 100;
    static final long LEASE_SECONDS = 10L;
    private static final long[] BACKOFF_SECONDS = {1L, 2L, 4L, 8L, 16L, 30L};

    private final DmOutboxMapper outboxMapper;
    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Scheduled(fixedDelayString = "${dm.outbox.poll-interval-ms:500}")
    public void relayDue() {
        LocalDateTime now = DmTimes.nowCn();
        List<DmOutbox> due = outboxMapper.selectDue(now, BATCH_SIZE);
        if (due == null || due.isEmpty()) {
            return;
        }
        for (DmOutbox row : due) {
            relaySingle(row, now);
        }
    }

    /** 单条投递（便于单测直调）。 */
    public boolean relaySingle(DmOutbox row, LocalDateTime now) {
        if (row == null || row.getId() == null) {
            return false;
        }
        int claimed = outboxMapper.claimLease(row.getId(), now, now.plusSeconds(LEASE_SECONDS));
        if (claimed != 1) {
            return false;
        }
        try {
            DmWsEvent event = new DmWsEvent(
                    1,
                    row.getEventId(),
                    row.getEventType(),
                    row.getConversationId() == null ? null : String.valueOf(row.getConversationId()),
                    row.getMessageId() == null ? null : String.valueOf(row.getMessageId()),
                    row.getRecipientId() == null ? null : String.valueOf(row.getRecipientId()),
                    row.getCreatedAt() == null ? null : DmTimes.toOffset(row.getCreatedAt()).toString());
            String json = objectMapper.writeValueAsString(event);
            redisTemplate.convertAndSend(DmOutboxService.CHANNEL, json);
            outboxMapper.markPublished(row.getId(), DmTimes.nowCn());
            return true;
        } catch (Exception e) {
            long attempts = row.getAttempts() == null ? 0L : row.getAttempts();
            int idx = (int) Math.min(attempts, BACKOFF_SECONDS.length - 1);
            long delayMs = BACKOFF_SECONDS[idx] * 1000L + ThreadLocalRandom.current().nextLong(0, 300);
            outboxMapper.markRetry(row.getId(), DmTimes.nowCn().plusNanos(delayMs * 1_000_000L));
            log.warn("DM outbox 投递失败将退避重试 id={} attempts={}: {}", row.getId(), attempts + 1, e.getMessage());
            return false;
        }
    }
}
