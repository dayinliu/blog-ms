package com.blog.interaction.dm.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 私信消息（interaction_db.dm_message，DM v1.0 §3.2）。
 * uk_dm_client(sender_id, client_msg_id) 幂等；uk_dm_media 保证一份媒体仅绑定一条消息。
 */
@Data
@TableName("dm_message")
public class DmMessage {

    @TableId(type = IdType.AUTO)
    private Long id;

    private Long conversationId;

    private Long senderId;

    private Long recipientId;

    /** 客户端消息 UUID（小写标准格式）。 */
    private String clientMsgId;

    /** 请求摘要 SHA-256（接收者+类型+规范化正文或私信媒体 ID）。 */
    private byte[] requestDigest;

    /** TEXT / IMAGE。 */
    private String msgType;

    /** 文本正文（统一 LF；IMAGE 为 NULL）。 */
    private String textBody;

    /** 私信媒体 ID（TEXT 为 NULL）。 */
    private Long mediaId;

    private LocalDateTime createdAt;

    /** 撤回时间；NULL 表示未撤回。撤回不删除记录，普通响应仅返回占位。 */
    private LocalDateTime recalledAt;

    public boolean recalled() {
        return recalledAt != null;
    }
}
