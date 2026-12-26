package com.blog.contract.dto;

import lombok.Data;

import java.time.LocalDateTime;

/** 媒体文件（契约 v1.0）。 */
@Data
public class MediaDTO {

    private Long id;
    private String url;
    private String objectKey;
    private String originalName;
    private String contentType;
    private Long size;
    private Long uploaderId;
    private LocalDateTime createdAt;
}
