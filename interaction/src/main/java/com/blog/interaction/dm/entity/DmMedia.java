package com.blog.interaction.dm.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 私信图片媒体业务态（interaction_db.dm_media，DM v1.0 §3.2/§6.5）：
 * 对象本体在 media-service 私有桶，本地仅元数据；TEMP→BOUND 在同一 interaction_db 事务内完成。
 */
@Data
@TableName("dm_media")
public class DmMedia {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 私有桶对象键 dm/yyyy/MM/{uuid}.{ext}（唯一）。 */
    private String objectKey;

    private Long uploaderId;

    /** 指定接收者 ID。 */
    private Long peerId;

    /** image/jpeg|image/png|image/webp|image/gif。 */
    private String contentType;

    /** 字节数 1..5242880。 */
    private Long sizeBytes;

    /** TEMP（30 分钟有效）/ BOUND（已绑定消息，永久）。 */
    private String status;

    /** TEMP 过期时间；BOUND 为 NULL。 */
    private LocalDateTime expiresAt;

    private LocalDateTime createdAt;
}
