package com.blog.article;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * article-service 启动类（契约 v2.0，端口 8102，库 article_db）。
 * Feign 接口仅从 blog-common-contract 扫描，禁止模块内自建。
 */
@SpringBootApplication
@MapperScan("com.blog.article.mapper")
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.blog.contract.feign")
@EnableScheduling
public class ArticleApplication {

    public static void main(String[] args) {
        SpringApplication.run(ArticleApplication.class, args);
    }
}
