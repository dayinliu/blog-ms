package com.blog.media;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;

/**
 * media-service 媒体服务（契约 v1.0，端口 8106，库 media_db + MinIO）。
 * 管理端图片上传：MinIO 对象存储 + media_db 元数据，bucket 启动时自动初始化（匿名只读）。
 */
@SpringBootApplication
@MapperScan("com.blog.media.mapper")
@EnableDiscoveryClient
public class MediaApplication {

    public static void main(String[] args) {
        SpringApplication.run(MediaApplication.class, args);
    }
}
