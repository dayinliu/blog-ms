package com.blog.article.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.DefaultJackson2JavaTypeMapper;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ 拓扑（契约 v2.0）：
 * <ul>
 *   <li>业务 Topic Exchange：{@code blog.topic}（durable），生产 routing key：article.published / article.updated / article.deleted / article.takedown</li>
 *   <li>消费队列 {@code article.stats.q}（durable）：绑定 interaction.liked / interaction.unliked / interaction.favorited /
 *       interaction.unfavorited / comment.created / comment.approved / comment.hidden / comment.deleted，
 *       按事件携带的最新总数幂等覆盖 like_count / favorite_count / comment_count</li>
 *   <li>死信 Exchange：{@code blog.dlx}（durable，声明为幂等操作）</li>
 * </ul>
 * 事件 payload 含 LocalDateTime，故为 Jackson2JsonMessageConverter 注册 JavaTimeModule，
 * 可信包限定 com.blog.contract / com.blog.common（__TypeId__ 反序列化）。
 */
@Configuration
public class RabbitMqConfig {

    public static final String TOPIC_EXCHANGE = "blog.topic";
    public static final String DLX_EXCHANGE = "blog.dlx";

    public static final String QUEUE_ARTICLE_STATS = "article.stats.q";
    public static final String QUEUE_ARTICLE_STATS_DLQ = "article.stats.dlq";
    public static final String RK_ARTICLE_STATS_DEAD = "article.stats.dead";

    public static final String RK_INTERACTION_LIKED = "interaction.liked";
    public static final String RK_INTERACTION_UNLIKED = "interaction.unliked";
    public static final String RK_INTERACTION_FAVORITED = "interaction.favorited";
    public static final String RK_INTERACTION_UNFAVORITED = "interaction.unfavorited";
    public static final String RK_COMMENT_CREATED = "comment.created";
    public static final String RK_COMMENT_APPROVED = "comment.approved";
    public static final String RK_COMMENT_HIDDEN = "comment.hidden";
    public static final String RK_COMMENT_DELETED = "comment.deleted";

    @Bean
    public TopicExchange blogTopicExchange() {
        return new TopicExchange(TOPIC_EXCHANGE, true, false);
    }

    @Bean
    public TopicExchange blogDlxExchange() {
        return new TopicExchange(DLX_EXCHANGE, true, false);
    }

    @Bean
    public Queue articleStatsQueue() {
        return QueueBuilder.durable(QUEUE_ARTICLE_STATS)
                .deadLetterExchange(DLX_EXCHANGE)
                .deadLetterRoutingKey(RK_ARTICLE_STATS_DEAD)
                .build();
    }

    @Bean
    public Queue articleStatsDlq() {
        return QueueBuilder.durable(QUEUE_ARTICLE_STATS_DLQ).build();
    }

    @Bean
    public Binding articleStatsDeadLetterBinding(Queue articleStatsDlq, TopicExchange blogDlxExchange) {
        return BindingBuilder.bind(articleStatsDlq).to(blogDlxExchange).with(RK_ARTICLE_STATS_DEAD);
    }

    @Bean
    public Binding articleStatsLikedBinding(Queue articleStatsQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(articleStatsQueue).to(blogTopicExchange).with(RK_INTERACTION_LIKED);
    }

    @Bean
    public Binding articleStatsUnlikedBinding(Queue articleStatsQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(articleStatsQueue).to(blogTopicExchange).with(RK_INTERACTION_UNLIKED);
    }

    @Bean
    public Binding articleStatsFavoritedBinding(Queue articleStatsQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(articleStatsQueue).to(blogTopicExchange).with(RK_INTERACTION_FAVORITED);
    }

    @Bean
    public Binding articleStatsUnfavoritedBinding(Queue articleStatsQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(articleStatsQueue).to(blogTopicExchange).with(RK_INTERACTION_UNFAVORITED);
    }

    @Bean
    public Binding articleStatsCommentCreatedBinding(Queue articleStatsQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(articleStatsQueue).to(blogTopicExchange).with(RK_COMMENT_CREATED);
    }

    @Bean
    public Binding articleStatsCommentApprovedBinding(Queue articleStatsQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(articleStatsQueue).to(blogTopicExchange).with(RK_COMMENT_APPROVED);
    }

    @Bean
    public Binding articleStatsCommentHiddenBinding(Queue articleStatsQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(articleStatsQueue).to(blogTopicExchange).with(RK_COMMENT_HIDDEN);
    }

    @Bean
    public Binding articleStatsCommentDeletedBinding(Queue articleStatsQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(articleStatsQueue).to(blogTopicExchange).with(RK_COMMENT_DELETED);
    }

    /** JSON 消息转换器：Spring Boot 自动装配到 RabbitTemplate / 监听容器，契约事件以 JSON 收发。 */
    @Bean
    public MessageConverter jackson2JsonMessageConverter() {
        ObjectMapper mapper = new ObjectMapper();
        mapper.registerModule(new JavaTimeModule());
        mapper.disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS);
        mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
        Jackson2JsonMessageConverter converter = new Jackson2JsonMessageConverter(
                mapper,
                "com.blog.contract.event",
                "com.blog.contract.dto",
                "com.blog.contract",
                "com.blog.common"
        );
        DefaultJackson2JavaTypeMapper typeMapper = new DefaultJackson2JavaTypeMapper();
        typeMapper.setTypePrecedence(DefaultJackson2JavaTypeMapper.TypePrecedence.TYPE_ID);
        typeMapper.setTrustedPackages("com.blog.contract.event", "com.blog.contract.dto", "com.blog.contract", "com.blog.common");
        converter.setJavaTypeMapper(typeMapper);
        return converter;
    }
}
