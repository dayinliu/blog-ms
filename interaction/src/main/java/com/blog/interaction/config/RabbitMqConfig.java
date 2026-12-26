package com.blog.interaction.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ 拓扑（契约 v2.0）：
 * <ul>
 *   <li>业务 Topic Exchange：{@code blog.topic}（durable，与既有服务共用）</li>
 *   <li>互动 routing key：interaction.liked / interaction.unliked / interaction.favorited /
 *       interaction.unfavorited / interaction.followed / interaction.unfollowed</li>
 *   <li>举报 routing key：report.handled</li>
 *   <li>死信 Exchange：{@code blog.dlx}（声明为幂等操作，供各消费方绑定死信队列）</li>
 * </ul>
 * 事件 payload 含 LocalDateTime，故为 Jackson2JsonMessageConverter 注册 JavaTimeModule
 * （与 article-service 的转换器配置保持一致，消费方按 __TypeId__ 反序列化）。
 */
@Configuration
public class RabbitMqConfig {

    public static final String TOPIC_EXCHANGE = "blog.topic";
    public static final String DLX_EXCHANGE = "blog.dlx";

    public static final String RK_LIKED = "interaction.liked";
    public static final String RK_UNLIKED = "interaction.unliked";
    public static final String RK_FAVORITED = "interaction.favorited";
    public static final String RK_UNFAVORITED = "interaction.unfavorited";
    public static final String RK_FOLLOWED = "interaction.followed";
    public static final String RK_UNFOLLOWED = "interaction.unfollowed";
    public static final String RK_REPORT_HANDLED = "report.handled";

    @Bean
    public TopicExchange blogTopicExchange() {
        return new TopicExchange(TOPIC_EXCHANGE, true, false);
    }

    @Bean
    public TopicExchange blogDlxExchange() {
        return new TopicExchange(DLX_EXCHANGE, true, false);
    }

    /** JSON 消息转换器：Spring Boot 自动装配到 RabbitTemplate，InteractionEvent/ReportEvent 以 JSON 发送。 */
    @Bean
    public MessageConverter jackson2JsonMessageConverter() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        return new Jackson2JsonMessageConverter(mapper);
    }
}
