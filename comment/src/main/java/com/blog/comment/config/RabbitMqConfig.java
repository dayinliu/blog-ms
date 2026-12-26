package com.blog.comment.config;

import org.springframework.amqp.core.ExchangeBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.amqp.support.converter.Jackson2JsonMessageConverter;
import org.springframework.amqp.support.converter.MessageConverter;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** RabbitMQ 生产端配置（契约 v2.0：Topic Exchange blog.topic，durable）。 */
@Configuration
public class RabbitMqConfig {

    public static final String TOPIC_EXCHANGE = "blog.topic";
    public static final String ROUTING_KEY_CREATED = "comment.created";
    public static final String ROUTING_KEY_APPROVED = "comment.approved";
    public static final String ROUTING_KEY_HIDDEN = "comment.hidden";
    public static final String ROUTING_KEY_DELETED = "comment.deleted";

    /** 生产者声明交换机（durable），消费方重复声明幂等。 */
    @Bean
    public TopicExchange blogTopicExchange() {
        return ExchangeBuilder.topicExchange(TOPIC_EXCHANGE).durable(true).build();
    }

    /** 事件体按 JSON 序列化，与消费方（notification-service）约定一致。 */
    @Bean
    public MessageConverter jacksonMessageConverter() {
        return new Jackson2JsonMessageConverter();
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory, MessageConverter jacksonMessageConverter) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMessageConverter(jacksonMessageConverter);
        return template;
    }
}
