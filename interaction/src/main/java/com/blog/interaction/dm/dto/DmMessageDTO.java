package com.blog.interaction.dm.dto;

import com.blog.interaction.dm.entity.DmMessage;
import com.fasterxml.jackson.databind.annotation.JsonSerialize;
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer;
import lombok.Data;

import java.time.OffsetDateTime;

/**
 * 私信消息 DTO（DM v1.0 §4.4）：全响应脱敏——已撤回消息仅返回占位（text/mediaId 为 null），
 * 绝不回显已清除或已撤回的正文与媒体标识。
 */
@Data
public class DmMessageDTO {

    @JsonSerialize(using = ToStringSerializer.class)
    private Long id;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long conversationId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long senderId;

    @JsonSerialize(using = ToStringSerializer.class)
    private Long recipientId;

    private String clientMsgId;

    /** TEXT / IMAGE（撤回占位仍保留类型）。 */
    private String type;

    /** 未撤回文本原文；撤回后为 null。 */
    private String text;

    /** 未撤回图片媒体 ID；撤回后为 null（读取走受控 /messages/{id}/image）。 */
    @JsonSerialize(using = ToStringSerializer.class)
    private Long mediaId;

    /** 受保护的相对读取路径（仅未撤回 IMAGE 返回，绝不含对象键/MinIO 地址/签名 URL）。 */
    private String imageUrl;

    private OffsetDateTime createdAt;

    private OffsetDateTime recalledAt;

    /** 撤回截止（createdAt + 120s），供门户展示撤回入口。 */
    private OffsetDateTime recallDeadline;

    public static DmMessageDTO of(DmMessage msg) {
        DmMessageDTO dto = new DmMessageDTO();
        dto.id = msg.getId();
        dto.conversationId = msg.getConversationId();
        dto.senderId = msg.getSenderId();
        dto.recipientId = msg.getRecipientId();
        dto.clientMsgId = msg.getClientMsgId();
        dto.type = msg.getMsgType();
        dto.createdAt = DmTimes.toOffset(msg.getCreatedAt());
        if (!msg.recalled()) {
            dto.text = msg.getTextBody();
            dto.mediaId = msg.getMediaId();
            if ("IMAGE".equals(msg.getMsgType()) && msg.getId() != null) {
                dto.imageUrl = "/api/v1/interaction/dm/messages/" + msg.getId() + "/image";
            }
            dto.recallDeadline = msg.getCreatedAt() == null
                    ? null : DmTimes.toOffset(msg.getCreatedAt().plusSeconds(120));
        } else {
            dto.recalledAt = DmTimes.toOffset(msg.getRecalledAt());
        }
        return dto;
    }

    /** 撤回占位 DTO（全响应脱敏统一入口）。 */
    public static DmMessageDTO recalledPlaceholder(DmMessage msg) {
        DmMessageDTO dto = new DmMessageDTO();
        dto.id = msg.getId();
        dto.conversationId = msg.getConversationId();
        dto.senderId = msg.getSenderId();
        dto.recipientId = msg.getRecipientId();
        dto.clientMsgId = msg.getClientMsgId();
        dto.type = msg.getMsgType();
        dto.createdAt = DmTimes.toOffset(msg.getCreatedAt());
        dto.recalledAt = DmTimes.toOffset(msg.getRecalledAt());
        return dto;
    }
}
