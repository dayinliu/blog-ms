package com.blog.contract.dto;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 私信私有媒体对象元数据（media-service /internal/media/private/objects 专用）。
 * 仅承载已验证的对象标识与元数据，绝不包含签名 URL、存储凭据或公开访问地址。
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
public class DmPrivateObjectDTO {

    /** 私有桶对象键：dm/yyyy/MM/{uuid}.{ext}，服务端生成。 */
    private String objectKey;

    /** 归一化 Content-Type：image/jpeg|image/png|image/webp|image/gif。 */
    private String contentType;

    /** 字节数（1..5MiB）。 */
    private Long size;
}
