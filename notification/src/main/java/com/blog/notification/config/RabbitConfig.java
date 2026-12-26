package com.blog.notification.config;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.support.converter.DefaultJackson2JavaTypeMapper;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * RabbitMQ 拓扑（契约 v2.0 §3）：消费队列 notification.q ← blog.topic 七个 routing key：
 * comment.created、article.published、article.takedown、
 * interaction.liked、interaction.favorited、interaction.followed、report.handled。
 *
 * <ul>
 *   <li>队列声明 x-dead-letter-exchange=blog.dlx、x-dead-letter-routing-key=notification.dead；
 *       消费失败经 application.yml 重试 3 次后以 {@code default-requeue-rejected=false} 拒绝，
 *       路由进 notification.dlq（由 blog.dlx 绑定）</li>
 *   <li>blog.topic / blog.dlx 与生产方（article/comment/interaction/search）重复声明幂等（参数一致）</li>
 *   <li>消息体为 JSON（CommentEvent / ArticleEvent / InteractionEvent / ReportEvent），
 *       契约 DTO 包 com.blog.contract 加入可信包</li>
 * </ul>
 */
@Configuration
public class RabbitConfig {

    public static final String QUEUE_NOTIFICATION = "notification.q";
    public static final String QUEUE_NOTIFICATION_DLQ = "notification.dlq";
    public static final String EXCHANGE_BLOG_TOPIC = "blog.topic";
    public static final String EXCHANGE_BLOG_DLX = "blog.dlx";

    public static final String ROUTING_KEY_COMMENT_CREATED = "comment.created";
    public static final String ROUTING_KEY_ARTICLE_PUBLISHED = "article.published";
    public static final String ROUTING_KEY_ARTICLE_TAKEDOWN = "article.takedown";
    public static final String ROUTING_KEY_INTERACTION_LIKED = "interaction.liked";
    public static final String ROUTING_KEY_INTERACTION_FAVORITED = "interaction.favorited";
    public static final String ROUTING_KEY_INTERACTION_FOLLOWED = "interaction.followed";
    public static final String ROUTING_KEY_REPORT_HANDLED = "report.handled";
    public static final String ROUTING_KEY_DEAD = "notification.dead";

    @Bean
    public Queue notificationQueue() {
        return QueueBuilder.durable(QUEUE_NOTIFICATION)
                .deadLetterExchange(EXCHANGE_BLOG_DLX)
                .deadLetterRoutingKey(ROUTING_KEY_DEAD)
                .build();
    }

    @Bean
    public Queue notificationDlq() {
        return QueueBuilder.durable(QUEUE_NOTIFICATION_DLQ).build();
    }

    @Bean
    public TopicExchange blogTopicExchange() {
        return ExchangeBuilder.topicExchange(EXCHANGE_BLOG_TOPIC)
                .durable(true)
                .build();
    }

    @Bean
    public TopicExchange blogDlxExchange() {
        return ExchangeBuilder.topicExchange(EXCHANGE_BLOG_DLX)
                .durable(true)
                .build();
    }

    @Bean
    public Binding commentCreatedBinding(Queue notificationQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(notificationQueue).to(blogTopicExchange).with(ROUTING_KEY_COMMENT_CREATED);
    }

    @Bean
    public Binding articlePublishedBinding(Queue notificationQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(notificationQueue).to(blogTopicExchange).with(ROUTING_KEY_ARTICLE_PUBLISHED);
    }

    @Bean
    public Binding articleTakedownBinding(Queue notificationQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(notificationQueue).to(blogTopicExchange).with(ROUTING_KEY_ARTICLE_TAKEDOWN);
    }

    @Bean
    public Binding interactionLikedBinding(Queue notificationQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(notificationQueue).to(blogTopicExchange).with(ROUTING_KEY_INTERACTION_LIKED);
    }

    @Bean
    public Binding interactionFavoritedBinding(Queue notificationQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(notificationQueue).to(blogTopicExchange).with(ROUTING_KEY_INTERACTION_FAVORITED);
    }

    @Bean
    public Binding interactionFollowedBinding(Queue notificationQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(notificationQueue).to(blogTopicExchange).with(ROUTING_KEY_INTERACTION_FOLLOWED);
    }

    @Bean
    public Binding reportHandledBinding(Queue notificationQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(notificationQueue).to(blogTopicExchange).with(ROUTING_KEY_REPORT_HANDLED);
    }

    @Bean
    public Binding deadLetterBinding(Queue notificationDlq, TopicExchange blogDlxExchange) {
        return BindingBuilder.bind(notificationDlq).to(blogDlxExchange).with(ROUTING_KEY_DEAD);
    }

    @Bean
    public MessageConverter jacksonMessageConverter() {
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
