package com.blog.user;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * user-service 启动类（契约 v2.0）。
 * 身份一律读网关下发的 X-User-* 头（common-core 自动装配 UserContextFilter），
 * 本服务签发 JWT，不解析 JWT。
 * Feign 仅扫描 contract 统一客户端包（个人主页聚合 ArticleInternalClient/InteractionInternalClient）。
 */
@SpringBootApplication
@MapperScan("com.blog.user.mapper")
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.blog.contract.feign")
public class UserApplication {

    public static void main(String[] args) {
        SpringApplication.run(UserApplication.class, args);
    }
}
