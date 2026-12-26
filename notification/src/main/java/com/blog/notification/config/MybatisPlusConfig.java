package com.blog.notification.config;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 配置（契约 v1.0）。
 *
 * <p>notification 表无乐观锁列，仅注册空拦截器占位。未启用 PaginationInnerInterceptor：
 * MP 3.5.9 起该拦截器依赖独立构件 mybatis-plus-jsqlparser，父 pom 未管理且约定不得自写版本号，
 * 故列表分页改为 Mapper 自定义 LIMIT/OFFSET + COUNT SQL 实现（与 article 模块一致，见
 * {@code NotificationMapper}）。</p>
 */
@Configuration
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        return new MybatisPlusInterceptor();
    }
}
