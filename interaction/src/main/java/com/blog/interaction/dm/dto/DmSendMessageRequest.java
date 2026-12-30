package com.blog.interaction.dm.dto;

import com.fasterxml.jackson.annotation.JsonAnySetter;
import com.fasterxml.jackson.annotation.JsonIgnore;
import jakarta.validation.constraints.NotBlank;
import lombok.Data;

import java.util.ArrayList;
import java.util.List;

/**
 * 发送消息请求（DM v1.0 §4.4）：TEXT 与 IMAGE 严格互斥；
 * 捕获任何未知/越权附加字段（如 senderId / unlocked / firstSentAt / recalledAt 等），
 * 由业务层统一拒绝并返回 40001（不修改全局 ObjectMapper）。
 */
@Data
public class DmSendMessageRequest {

    /** 接收者 ID（JSON 字符串数字）。 */
    @NotBlank(message = "peerId 不能为空")
    private String peerId;

    /** 客户端消息 UUID（规范化为小写标准格式）。 */
    @NotBlank(message = "clientMsgId 不能为空")
    private String clientMsgId;

    /** TEXT / IMAGE。 */
    @NotBlank(message = "type 不能为空")
    private String type;

    /** 文本正文（统一 LF，1~1000 code point）。 */
    private String text;

    /** 私信媒体 ID（仅 IMAGE）。 */
    private String mediaId;

    @JsonIgnore
    private final List<String> unknownFields = new ArrayList<>();

    @JsonAnySetter
    public void captureUnknown(String name, Object value) {
        unknownFields.add(name);
    }

    @JsonIgnore
    public boolean hasUnknownFields() {
        return !unknownFields.isEmpty();
    }
}
