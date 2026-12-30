package com.blog.interaction.dm.ws;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 私信 WS 实时通知帧与跨实例 Pub/Sub 载荷（DM v1.0 §7.7）。
 * 仅携带必要标识与时间，绝不包含正文、图片、私有对象键、JWT、票据或审核证据。
 * ID 字段统一使用十进制字符串，避免 JS 大整数精度丢失。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DmWsEvent {

    private int version;

    private String eventId;

    private String type;

    private String conversationId;

    private String messageId;

    /** 仅内部 Redis Pub/Sub 路由用（下发给客户端时可忽略/置空）。 */
    private String recipientId;

    private String occurredAt;

    /** 生成下发给客户端的纯通知副本（不含内部路由字段 recipientId）。 */
    public DmWsEvent toClientFrame() {
        return new DmWsEvent(version, eventId, type, conversationId, messageId, null, occurredAt);
    }
}
