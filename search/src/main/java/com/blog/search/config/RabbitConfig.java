package com.blog.search.config;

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
 * RabbitMQ 拓扑（契约 v2.0）：Topic 交换机 blog.topic，队列 search.q（配置 blog.dlx → search.dlq），routing key article.*。
 */
@Configuration
public class RabbitConfig {

    public static final String QUEUE_SEARCH = "search.q";
    public static final String QUEUE_SEARCH_DLQ = "search.dlq";
    public static final String EXCHANGE_BLOG_TOPIC = "blog.topic";
    public static final String EXCHANGE_BLOG_DLX = "blog.dlx";
    public static final String ROUTING_KEY_ARTICLE = "article.*";
    public static final String ROUTING_KEY_DEAD = "search.dead";

    @Bean
    public Queue searchQueue() {
        return QueueBuilder.durable(QUEUE_SEARCH)
                .deadLetterExchange(EXCHANGE_BLOG_DLX)
                .deadLetterRoutingKey(ROUTING_KEY_DEAD)
                .build();
    }

    @Bean
    public Queue searchDlq() {
        return QueueBuilder.durable(QUEUE_SEARCH_DLQ).build();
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
    public Binding searchBinding(Queue searchQueue, TopicExchange blogTopicExchange) {
        return BindingBuilder.bind(searchQueue).to(blogTopicExchange).with(ROUTING_KEY_ARTICLE);
    }

    @Bean
    public Binding searchDeadLetterBinding(Queue searchDlq, TopicExchange blogDlxExchange) {
        return BindingBuilder.bind(searchDlq).to(blogDlxExchange).with(ROUTING_KEY_DEAD);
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
