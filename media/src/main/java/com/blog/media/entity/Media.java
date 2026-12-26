package com.blog.media.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 媒体文件元数据表（media_db.media，契约 v1.0）。对象实体存 MinIO，本表只存元数据。 */
@Data
@TableName("media")
public class Media {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** MinIO 对象键（唯一）。 */
    private String objectKey;

    /** 公开访问 URL（MINIO_PUBLIC_URL 或 endpoint+bucket 拼接）。 */
    private String url;

    private String originalName;

    private String contentType;

    /** 字节数。 */
    private Long size;

    private Long uploaderId;

    private LocalDateTime createdAt;

    private LocalDateTime updatedAt;
}
