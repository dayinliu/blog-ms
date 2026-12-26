package com.blog.article.config;

import com.baomidou.mybatisplus.extension.plugins.MybatisPlusInterceptor;
import com.baomidou.mybatisplus.extension.plugins.inner.OptimisticLockerInnerInterceptor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * MyBatis-Plus 配置（契约 v1.0）。
 *
 * <p>仅注册乐观锁拦截器（article.version）。分页不使用 PaginationInnerInterceptor：
 * MP 3.5.9 起该拦截器依赖独立构件 mybatis-plus-jsqlparser，父 pom 未管理且约定不得自写版本号，
 * 故所有列表分页改为 Mapper 自定义 LIMIT/OFFSET + COUNT SQL 实现（见 {@code ArticleMapper}）。</p>
 */
@Configuration
public class MybatisPlusConfig {

    @Bean
    public MybatisPlusInterceptor mybatisPlusInterceptor() {
        MybatisPlusInterceptor interceptor = new MybatisPlusInterceptor();
        interceptor.addInnerInterceptor(new OptimisticLockerInnerInterceptor());
        return interceptor;
    }
}
