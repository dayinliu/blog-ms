package com.blog.interaction.dm.service;

import com.blog.interaction.dm.dto.DmTimes;
import com.blog.interaction.dm.entity.DmOutbox;
import com.blog.interaction.dm.mapper.DmOutboxMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.time.LocalDateTime;
import java.util.UUID;

/**
 * 私信实时事件 outbox（DM v1.0 §7.7/§7.8）：业务事务内写入（随事务回滚），
 * 提交后由 {@code DmOutboxRelayJob} 投递 Redis Pub/Sub。事件仅携带必要标识与时间，
 * 不包含正文、图片、私有对象键、JWT、票据或审核证据。
 */
@Service
@RequiredArgsConstructor
public class DmOutboxService {

    /** Redis Pub/Sub 频道：各实例仅向本机对应用户的连接推送。 */
    public static final String CHANNEL = "dm:events";

    public static final String MESSAGE_CREATED = "MESSAGE_CREATED";
    public static final String MESSAGE_RECALLED = "MESSAGE_RECALLED";
    public static final String READ_UPDATED = "READ_UPDATED";
    public static final String PERMISSION_CHANGED = "PERMISSION_CHANGED";
    public static final String CONVERSATION_CLEARED = "CONVERSATION_CLEARED";
    public static final String SESSION_REVOKED = "SESSION_REVOKED";
    public static final String PING = "PING";
    public static final String PONG = "PONG";

    private final DmOutboxMapper dmOutboxMapper;

    /** 在业务事务内追加单用户维度事件（双方各生成一条）。 */
    public void append(String eventType, long conversationId, Long messageId, long recipientId) {
        DmOutbox event = new DmOutbox();
        event.setEventId(UUID.randomUUID().toString().toLowerCase());
        event.setEventType(eventType);
        event.setConversationId(conversationId);
        event.setMessageId(messageId);
        event.setRecipientId(recipientId);
        LocalDateTime now = DmTimes.nowCn();
        event.setCreatedAt(now);
        event.setNextAttemptAt(now);
        event.setAttempts(0L);
        dmOutboxMapper.insert(event);
    }
}
