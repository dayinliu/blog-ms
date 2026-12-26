package com.blog.notification;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * notification-service 站内信服务（契约 v1.0，端口 8105，库 notification_db）。
 * 消费 comment.created / article.published 生成站内信；Feign 接口仅从 blog-common-contract 扫描。
 */
@SpringBootApplication
@MapperScan("com.blog.notification.mapper")
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.blog.contract.feign")
public class NotificationApplication {

    public static void main(String[] args) {
        SpringApplication.run(NotificationApplication.class, args);
    }
}
