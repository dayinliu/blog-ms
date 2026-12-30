package com.blog.media.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * MinIO 连接配置（契约 v1.0）：键名与 ARCHITECTURE.md 第 7 节一致。
 * 本地默认值仅供开发，容器内经环境变量注入。
 */
@Data
@ConfigurationProperties(prefix = "minio")
public class MinioProperties {

    /** MinIO S3 API 地址，如 http://minio.blog:9000。 */
    private String endpoint = "http://127.0.0.1:9000";

    private String accessKey = "minioadmin";

    private String secretKey = "minioadmin";

    /** bucket 名（不存在则启动时创建并设置匿名只读策略）。 */
    private String bucket = "blog-media";

    /** 私信私有 bucket 名（DM v1.0 §6.2）：仅创建，绝不设置匿名读策略。 */
    private String privateBucket = "blog-media-private";

    /** 对象公开访问 URL 前缀（如 CDN/网关地址）；留空则回退 endpoint + "/" + bucket。 */
    private String publicUrl = "";
}
