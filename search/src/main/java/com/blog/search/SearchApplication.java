package com.blog.search;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * search-service 搜索服务（契约 v1.0）：端口 8104，唯一数据源 Elasticsearch。
 * <p>只消费 MQ 维护索引 + 提供搜索查询；Feign 接口仅使用 blog-common-contract 中的定义。</p>
 */
@SpringBootApplication
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.blog.contract.feign")
public class SearchApplication {

    public static void main(String[] args) {
        SpringApplication.run(SearchApplication.class, args);
    }
}
