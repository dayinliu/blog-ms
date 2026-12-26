package com.blog.admin;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.cloud.client.discovery.EnableDiscoveryClient;
import org.springframework.cloud.openfeign.EnableFeignClients;

/**
 * admin-service 管理后台 BFF（契约 v1.0，端口 8107，无自有数据库）。
 *
 * <p>聚合/透传 article、comment、user、media 四个服务；Feign 接口只允许定义在
 * blog-common-contract，这里按契约扫描 com.blog.contract.feign 包。</p>
 */
@SpringBootApplication
@EnableDiscoveryClient
@EnableFeignClients(basePackages = "com.blog.contract.feign")
public class AdminApplication {

    public static void main(String[] args) {
        SpringApplication.run(AdminApplication.class, args);
    }
}
