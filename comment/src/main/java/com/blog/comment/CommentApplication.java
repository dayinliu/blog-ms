package com.blog.comment;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * comment-service 评论服务（契约 v1.0，端口 8103）。
 * Feign 接口仅从 blog-common-contract 扫描，禁止模块内自建。
 */
@SpringBootApplication
@MapperScan("com.blog.comment.mapper")
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.blog.contract.feign")
public class CommentApplication {

    public static void main(String[] args) {
        SpringApplication.run(CommentApplication.class, args);
    }
}
